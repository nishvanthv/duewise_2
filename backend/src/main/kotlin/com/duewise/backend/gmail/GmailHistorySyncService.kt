package com.duewise.backend.gmail

import com.duewise.backend.config.GmailSyncConfig
import com.duewise.backend.db.AuditLogRepository
import com.duewise.backend.db.CandidateSyncInput
import com.duewise.backend.db.DueItemCloudRepository
import com.duewise.backend.db.GmailAccountRepository
import com.duewise.backend.db.GmailAccountSummary
import com.duewise.backend.db.NotificationClaimStatus
import com.duewise.backend.db.NotificationEventRepository
import com.duewise.backend.db.ProcessedMessageRef
import com.duewise.backend.db.SyncJobRecord
import com.duewise.backend.db.SyncJobRepository
import com.duewise.backend.db.UserRepository
import com.duewise.backend.monitoring.SyncMetricsRegistry
import com.duewise.backend.notifications.FcmPushService
import com.duewise.backend.notifications.PushEventType
import com.duewise.engine.parser.OnDeviceTransactionParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.TimeZone
import java.util.UUID

data class WebhookProcessingOutcome(
    val httpStatusCode: Int,
    val status: String,
    val accountsProcessed: Int = 0,
    val messagesScanned: Int = 0,
    val itemsUpserted: Int = 0,
    val expiredHistoryRecoveries: Int = 0,
    val errorDetail: String? = null
)

data class RetrySweepResult(
    val checked: Int,
    val succeeded: Int,
    val rescheduled: Int,
    val failed: Int,
    val jobResults: List<SyncExecutionResult>
)

class GmailHistorySyncService(
    private val syncConfig: GmailSyncConfig,
    private val userRepository: UserRepository,
    private val accountRepository: GmailAccountRepository,
    private val syncJobRepository: SyncJobRepository,
    private val dueItemRepository: DueItemCloudRepository,
    private val notificationEventRepository: NotificationEventRepository,
    private val auditLogRepository: AuditLogRepository,
    private val tokenProvider: GmailAccessTokenProvider,
    private val gmailApiClient: GmailApiClient,
    private val rateLimiter: GmailRateLimiter,
    private val initialSyncService: GmailInitialSyncService,
    private val metricsRegistry: SyncMetricsRegistry,
    private val fcmPushService: FcmPushService? = null,
    private val syncLockRegistry: SyncLockRegistry = SyncLockRegistry()
) {
    private val logger = LoggerFactory.getLogger(GmailHistorySyncService::class.java)

    /**
     * Handles an authenticated Pub/Sub push notification.
     * Pub/Sub payload ONLY supplies emailAddress + historyId to trigger Gmail API retrieval —
     * it is NEVER parsed as email contents.
     */
    suspend fun processPubSubNotification(
        pubsubMessageId: String,
        gmailEmail: String,
        incomingHistoryId: Long,
        subscriptionName: String?
    ): WebhookProcessingOutcome {
        metricsRegistry.incWebhookReceived()

        val claim = notificationEventRepository.claimOrCheckDuplicate(
            pubsubMessageId = pubsubMessageId,
            gmailEmail = gmailEmail,
            historyId = incomingHistoryId,
            subscriptionName = subscriptionName
        )

        if (claim.status == NotificationClaimStatus.DUPLICATE_IGNORED) {
            metricsRegistry.incWebhookDuplicateIgnored()
            return WebhookProcessingOutcome(
                httpStatusCode = 200,
                status = "duplicate_ignored"
            )
        }

        val matchingAccounts = accountRepository.findActiveAccountsByEmail(gmailEmail)
        if (matchingAccounts.isEmpty()) {
            metricsRegistry.incWebhookStaleIgnored()
            notificationEventRepository.markIgnored(pubsubMessageId, "no_active_account")
            return WebhookProcessingOutcome(
                httpStatusCode = 200,
                status = "ignored_no_account"
            )
        }

        var processedCount = 0
        var totalScanned = 0
        var totalUpserted = 0
        var recoveryCount = 0
        var staleCount = 0
        var reauthSkipped = 0
        var retryableError: String? = null

        for (account in matchingAccounts) {
            if (account.status == "REAUTH_REQUIRED" || account.tokenStatus == "REVOKED") {
                reauthSkipped++
                continue
            }
            if (account.lastHistoryId != null && incomingHistoryId <= account.lastHistoryId) {
                staleCount++
                continue
            }

            val result = syncAccountIncremental(
                account = account,
                triggerHistoryId = incomingHistoryId,
                idempotencyKey = "history_${account.id}_${pubsubMessageId.take(80)}"
            )

            when (result.status) {
                "SUCCEEDED" -> {
                    processedCount++
                    totalScanned += result.newMessagesInspected
                    totalUpserted += result.itemsUpserted
                    if (result.recoveredFromExpiredHistory) {
                        recoveryCount++
                    }
                }
                "RETRY_SCHEDULED" -> {
                    retryableError = result.errorMessage ?: result.errorCode ?: "transient_sync_error"
                }
                else -> {
                    // Permanent errors (e.g., invalid_grant) are recorded on account/sync_jobs; do not NACK endlessly
                    if (result.retryable) {
                        retryableError = result.errorMessage ?: result.errorCode ?: "transient_sync_error"
                    }
                }
            }
        }

        if (retryableError != null) {
            metricsRegistry.incWebhookFailed()
            notificationEventRepository.markFailed(
                pubsubMessageId = pubsubMessageId,
                retryable = true,
                errorDetail = retryableError
            )
            return WebhookProcessingOutcome(
                httpStatusCode = 503,
                status = "retry_scheduled",
                accountsProcessed = processedCount,
                messagesScanned = totalScanned,
                itemsUpserted = totalUpserted,
                expiredHistoryRecoveries = recoveryCount,
                errorDetail = retryableError
            )
        }

        if (processedCount == 0 && staleCount > 0 && reauthSkipped == 0) {
            metricsRegistry.incWebhookStaleIgnored()
            notificationEventRepository.markIgnored(pubsubMessageId, "stale_history_id")
            return WebhookProcessingOutcome(
                httpStatusCode = 200,
                status = "stale_ignored"
            )
        }

        metricsRegistry.incWebhookProcessed()
        notificationEventRepository.markProcessed(
            pubsubMessageId = pubsubMessageId,
            detail = "accounts=$processedCount,scanned=$totalScanned,upserted=$totalUpserted,recoveries=$recoveryCount"
        )
        return WebhookProcessingOutcome(
            httpStatusCode = 200,
            status = "processed",
            accountsProcessed = processedCount,
            messagesScanned = totalScanned,
            itemsUpserted = totalUpserted,
            expiredHistoryRecoveries = recoveryCount
        )
    }

    suspend fun syncAccountIncremental(
        account: GmailAccountSummary,
        triggerHistoryId: Long? = null,
        idempotencyKey: String = "history_${account.id}_${System.currentTimeMillis()}",
        existingJob: SyncJobRecord? = null
    ): SyncExecutionResult {
        val lock = syncLockRegistry.accountLock(account.id)
        return lock.withLock {
            // Re-read fresh account state under lock so we observe the latest lastHistoryId
            val freshAccount = accountRepository.findActiveForUser(account.userId, account.id)
                ?: return@withLock SyncExecutionResult(
                    jobId = existingJob?.id ?: UUID.randomUUID(),
                    accountId = account.id,
                    status = "FAILED",
                    messagesListed = 0,
                    newMessagesInspected = 0,
                    itemsUpserted = 0,
                    lastHistoryId = null,
                    errorCode = "account_not_found",
                    errorMessage = "Active Gmail account not found."
                )

            val user = userRepository.findActiveById(freshAccount.userId)
                ?: return@withLock SyncExecutionResult(
                    jobId = existingJob?.id ?: UUID.randomUUID(),
                    accountId = freshAccount.id,
                    status = "FAILED",
                    messagesListed = 0,
                    newMessagesInspected = 0,
                    itemsUpserted = 0,
                    lastHistoryId = null,
                    errorCode = "user_not_found",
                    errorMessage = "Active user not found."
                )

            val job = existingJob ?: syncJobRepository.createOrReuseJob(
                userId = freshAccount.userId,
                gmailAccountId = freshAccount.id,
                jobType = if (freshAccount.lastHistoryId == null) "INITIAL" else "HISTORY",
                idempotencyKey = idempotencyKey
            )

            val baselineHistoryId = freshAccount.lastHistoryId
            if (baselineHistoryId == null) {
                return@withLock initialSyncService.executeJob(
                    job = job,
                    accountEmail = freshAccount.gmailEmail,
                    allInboxScanEnabled = freshAccount.allInboxScanEnabled,
                    userTimezone = user.timezone,
                    defaultCurrency = user.defaultCurrency
                )
            }

            syncJobRepository.markRunning(job.id, freshAccount.id)

            try {
                val discoveredIds = linkedSetOf<String>()
                var maxHistoryId = listOfNotNull(baselineHistoryId, triggerHistoryId).maxOrNull() ?: baselineHistoryId
                var pageToken: String? = null
                var pageCount = 0
                val labelFilter = if (freshAccount.allInboxScanEnabled) null else "INBOX"

                do {
                    val page = executeGmailCall(freshAccount.userId, freshAccount.id) { token ->
                        gmailApiClient.listHistory(
                            accessToken = token,
                            startHistoryId = baselineHistoryId,
                            historyTypes = listOf("messageAdded"),
                            labelId = labelFilter,
                            maxResults = syncConfig.historyPageSize,
                            pageToken = pageToken
                        )
                    }

                    page.historyId?.toLongOrNull()?.let { hid ->
                        maxHistoryId = maxOf(maxHistoryId, hid)
                    }

                    for (record in page.history.orEmpty()) {
                        record.id.toLongOrNull()?.let { recHid ->
                            maxHistoryId = maxOf(maxHistoryId, recHid)
                        }
                        val addedMessages = record.messagesAdded.orEmpty().mapNotNull { it.message }
                        val refs = addedMessages.ifEmpty { record.messages.orEmpty() }
                        for (ref in refs) {
                            if (ref.id.isBlank()) continue
                            val labels = ref.labelIds.orEmpty()
                            if ("TRASH" in labels || "SPAM" in labels) continue
                            if (!freshAccount.allInboxScanEnabled &&
                                ("CATEGORY_PROMOTIONS" in labels || "CATEGORY_SOCIAL" in labels)
                            ) {
                                continue
                            }
                            discoveredIds.add(ref.id)
                        }
                    }

                    pageToken = page.nextPageToken?.takeIf { it.isNotBlank() }
                    pageCount++
                } while (pageToken != null && pageCount < syncConfig.historyMaxPages)

                if (pageToken != null) {
                    logger.warn(
                        "Gmail history exceeded historyMaxPages={} for account={}; running full sync recovery instead of skipping pages.",
                        syncConfig.historyMaxPages,
                        freshAccount.id
                    )
                    auditLogRepository.record(
                        userId = freshAccount.userId,
                        gmailAccountId = freshAccount.id,
                        action = "GMAIL_HISTORY_TRUNCATED_RECOVERY",
                        actor = "SYSTEM",
                        metadataJson = AuditLogRepository.buildMetadata(
                            "startHistoryId" to baselineHistoryId,
                            "historyMaxPages" to syncConfig.historyMaxPages
                        )
                    )
                    val recovered = initialSyncService.executeJob(
                        job = job,
                        accountEmail = freshAccount.gmailEmail,
                        allInboxScanEnabled = freshAccount.allInboxScanEnabled,
                        userTimezone = user.timezone,
                        defaultCurrency = user.defaultCurrency
                    )
                    if (recovered.status == "SUCCEEDED") {
                        metricsRegistry.incHistorySyncSucceeded(recovered.newMessagesInspected, recovered.itemsUpserted)
                    } else {
                        metricsRegistry.incHistorySyncFailed()
                    }
                    return@withLock recovered.copy(recoveredFromExpiredHistory = true)
                }

                val knownIds = syncJobRepository.findKnownMessageIds(freshAccount.id, discoveredIds)
                val pendingIds = discoveredIds.filterNot { it in knownIds }
                val userZone = TimeZone.getTimeZone(user.timezone)
                val candidateInputs = mutableListOf<CandidateSyncInput>()
                var inspectedCount = 0

                for (batch in pendingIds.chunked(syncConfig.batchConcurrency)) {
                    val details = coroutineScope {
                        batch.map { msgId ->
                            async {
                                try {
                                    executeGmailCall(freshAccount.userId, freshAccount.id) { token ->
                                        gmailApiClient.getMessage(
                                            accessToken = token,
                                            messageId = msgId,
                                            format = "full"
                                        )
                                    }
                                } catch (_: GmailMessageNotFoundException) {
                                    // Message deleted between history event and fetch; skip safely
                                    null
                                } catch (ex: Exception) {
                                    if (ex is OAuthTokenRevokedException ||
                                        ex is GmailPermissionException ||
                                        ex is CancellationException
                                    ) {
                                        throw ex
                                    }
                                    logger.warn(
                                        "Skipping history message {} for account {}: {}",
                                        msgId,
                                        freshAccount.id,
                                        ex.message
                                    )
                                    null
                                }
                            }
                        }.awaitAll()
                    }

                    for (detail in details) {
                        if (detail == null) continue
                        inspectedCount++
                        val msgHistory = detail.historyId?.toLongOrNull()
                        if (msgHistory != null) {
                            maxHistoryId = maxOf(maxHistoryId, msgHistory)
                        }

                        val parsed = initialSyncService.parseMessageTransiently(
                            detail = detail,
                            accountEmail = freshAccount.gmailEmail,
                            defaultCurrency = user.defaultCurrency,
                            userZone = userZone
                        )

                        candidateInputs.add(
                            CandidateSyncInput(
                                gmailMessageId = detail.id,
                                historyId = msgHistory,
                                internalDateMs = detail.internalDate?.toLongOrNull(),
                                candidate = parsed
                            )
                        )
                    }
                }

                val upsertResults = dueItemRepository.upsertParsedCandidates(
                    userId = freshAccount.userId,
                    gmailAccountId = freshAccount.id,
                    userZoneId = user.timezone,
                    inputs = candidateInputs
                )

                val processedRefs = upsertResults.map { res ->
                    ProcessedMessageRef(
                        gmailMessageId = res.gmailMessageId,
                        historyId = res.historyId,
                        internalDateMs = res.internalDateMs,
                        parserVersion = OnDeviceTransactionParser.PARSER_VERSION,
                        matchedDueItemId = res.matchedDueItemId
                    )
                }
                syncJobRepository.recordMessageRefs(freshAccount.userId, freshAccount.id, processedRefs)

                val upsertedCount = upsertResults.count { it.wasCreatedOrUpdated }
                syncJobRepository.markSucceeded(
                    jobId = job.id,
                    accountId = freshAccount.id,
                    historyId = maxHistoryId,
                    messagesScanned = inspectedCount,
                    itemsUpserted = upsertedCount
                )

                metricsRegistry.incHistorySyncSucceeded(inspectedCount, upsertedCount)
                auditLogRepository.record(
                    userId = freshAccount.userId,
                    gmailAccountId = freshAccount.id,
                    action = "GMAIL_HISTORY_SYNC_COMPLETED",
                    actor = "SYSTEM",
                    metadataJson = AuditLogRepository.buildMetadata(
                        "startHistoryId" to baselineHistoryId,
                        "endHistoryId" to maxHistoryId,
                        "listed" to discoveredIds.size,
                        "inspected" to inspectedCount,
                        "upserted" to upsertedCount
                    )
                )

                if (upsertedCount > 0) {
                    fcmPushService?.notifyUser(
                        userId = freshAccount.userId,
                        eventType = PushEventType.NEW_BILLS_DETECTED,
                        accountId = freshAccount.id,
                        itemsUpserted = upsertedCount,
                        messagesScanned = inspectedCount
                    )
                }

                return@withLock SyncExecutionResult(
                    jobId = job.id,
                    accountId = freshAccount.id,
                    status = "SUCCEEDED",
                    messagesListed = discoveredIds.size,
                    newMessagesInspected = inspectedCount,
                    itemsUpserted = upsertedCount,
                    lastHistoryId = maxHistoryId
                )
            } catch (_: GmailHistoryExpiredException) {
                logger.warn(
                    "Expired Gmail historyId={} for account {}; running full sync recovery.",
                    baselineHistoryId,
                    freshAccount.id
                )
                metricsRegistry.incHistoryExpiredRecovery()
                auditLogRepository.record(
                    userId = freshAccount.userId,
                    gmailAccountId = freshAccount.id,
                    action = "GMAIL_HISTORY_EXPIRED_RECOVERY",
                    actor = "SYSTEM",
                    metadataJson = """{"expiredStartHistoryId":$baselineHistoryId}"""
                )

                val recovered = initialSyncService.executeJob(
                    job = job,
                    accountEmail = freshAccount.gmailEmail,
                    allInboxScanEnabled = freshAccount.allInboxScanEnabled,
                    userTimezone = user.timezone,
                    defaultCurrency = user.defaultCurrency
                )
                if (recovered.status == "SUCCEEDED") {
                    metricsRegistry.incHistorySyncSucceeded(recovered.newMessagesInspected, recovered.itemsUpserted)
                } else {
                    metricsRegistry.incHistorySyncFailed()
                }
                return@withLock recovered.copy(recoveredFromExpiredHistory = true)
            } catch (ce: CancellationException) {
                throw ce
            } catch (revoked: OAuthTokenRevokedException) {
                metricsRegistry.incHistorySyncFailed()
                syncJobRepository.markFailed(
                    jobId = job.id,
                    accountId = freshAccount.id,
                    errorCode = "invalid_grant",
                    errorMessage = revoked.message ?: "OAuth refresh token revoked"
                )
                fcmPushService?.notifyUser(
                    userId = freshAccount.userId,
                    eventType = PushEventType.GMAIL_AUTH_ERROR,
                    accountId = freshAccount.id,
                    errorCode = "invalid_grant"
                )
                return@withLock SyncExecutionResult(
                    jobId = job.id,
                    accountId = freshAccount.id,
                    status = "FAILED",
                    messagesListed = 0,
                    newMessagesInspected = 0,
                    itemsUpserted = 0,
                    lastHistoryId = null,
                    errorCode = "invalid_grant",
                    errorMessage = revoked.message,
                    retryable = false
                )
            } catch (perm: GmailPermissionException) {
                metricsRegistry.incHistorySyncFailed()
                accountRepository.markTokenStatus(
                    accountId = freshAccount.id,
                    tokenStatus = "REAUTH_REQUIRED",
                    accountStatus = "REAUTH_REQUIRED",
                    errorCode = perm.reason,
                    errorMessage = perm.message
                )
                syncJobRepository.markFailed(
                    jobId = job.id,
                    accountId = freshAccount.id,
                    errorCode = perm.reason,
                    errorMessage = perm.message ?: "Insufficient Gmail permissions"
                )
                fcmPushService?.notifyUser(
                    userId = freshAccount.userId,
                    eventType = PushEventType.GMAIL_AUTH_ERROR,
                    accountId = freshAccount.id,
                    errorCode = perm.reason
                )
                return@withLock SyncExecutionResult(
                    jobId = job.id,
                    accountId = freshAccount.id,
                    status = "FAILED",
                    messagesListed = 0,
                    newMessagesInspected = 0,
                    itemsUpserted = 0,
                    lastHistoryId = null,
                    errorCode = perm.reason,
                    errorMessage = perm.message,
                    retryable = false
                )
            } catch (ex: Exception) {
                val isTransient = ex is GmailRateLimitException ||
                    ex is GmailTransientException ||
                    ex !is GmailApiException
                val errCode = when (ex) {
                    is GmailRateLimitException -> "rate_limited"
                    is GmailTransientException -> "gmail_http_${ex.statusCode}"
                    is GmailApiException -> "gmail_http_${ex.statusCode}"
                    else -> "history_sync_error"
                }
                val errMsg = ex.message ?: "History sync failed"

                val scheduledRetry = if (isTransient) {
                    syncJobRepository.scheduleRetryOrFail(
                        jobId = job.id,
                        accountId = freshAccount.id,
                        errorCode = errCode,
                        errorMessage = errMsg,
                        retryBaseSeconds = syncConfig.retryBaseSeconds,
                        retryMaxSeconds = syncConfig.retryMaxSeconds
                    )
                } else {
                    syncJobRepository.markFailed(job.id, freshAccount.id, errCode, errMsg)
                    false
                }

                if (scheduledRetry) {
                    metricsRegistry.incSyncJobRetryScheduled()
                } else {
                    metricsRegistry.incSyncJobDeadLettered()
                    metricsRegistry.incHistorySyncFailed()
                }

                return@withLock SyncExecutionResult(
                    jobId = job.id,
                    accountId = freshAccount.id,
                    status = if (scheduledRetry) "RETRY_SCHEDULED" else "FAILED",
                    messagesListed = 0,
                    newMessagesInspected = 0,
                    itemsUpserted = 0,
                    lastHistoryId = null,
                    errorCode = errCode,
                    errorMessage = errMsg,
                    retryable = scheduledRetry
                )
            }
        }
    }

    suspend fun processPendingRetries(
        specificJobId: UUID? = null,
        limit: Int = 25
    ): RetrySweepResult {
        val jobs = if (specificJobId != null) {
            listOfNotNull(syncJobRepository.getJobById(specificJobId))
        } else {
            syncJobRepository.listDueRetryJobs(now = Instant.now(), limit = limit)
        }

        val results = mutableListOf<SyncExecutionResult>()
        var succeeded = 0
        var rescheduled = 0
        var failed = 0

        for (job in jobs) {
            val account = accountRepository.findActiveForUser(job.userId, job.gmailAccountId)
            val user = userRepository.findActiveById(job.userId)
            if (account == null || user == null) {
                syncJobRepository.markFailed(job.id, job.gmailAccountId, "account_not_found", "Account or user no longer active")
                failed++
                continue
            }

            val res = if (job.jobType == "HISTORY" && account.lastHistoryId != null) {
                syncAccountIncremental(account = account, existingJob = job)
            } else {
                syncLockRegistry.accountLock(account.id).withLock {
                    initialSyncService.executeJob(
                        job = job,
                        accountEmail = account.gmailEmail,
                        allInboxScanEnabled = account.allInboxScanEnabled,
                        userTimezone = user.timezone,
                        defaultCurrency = user.defaultCurrency
                    )
                }
            }

            results.add(res)
            when (res.status) {
                "SUCCEEDED" -> succeeded++
                "RETRY_SCHEDULED" -> rescheduled++
                else -> failed++
            }
        }

        return RetrySweepResult(
            checked = jobs.size,
            succeeded = succeeded,
            rescheduled = rescheduled,
            failed = failed,
            jobResults = results
        )
    }

    private suspend fun <T> executeGmailCall(
        userId: UUID,
        accountId: UUID,
        call: suspend (accessToken: String) -> T
    ): T {
        var currentToken = tokenProvider.getAccessToken(userId, accountId, forceRefresh = false)
        return rateLimiter.execute(
            accountId = accountId,
            onUnauthorizedRefresh = {
                currentToken = tokenProvider.getAccessToken(userId, accountId, forceRefresh = true)
            }
        ) {
            call(currentToken)
        }
    }
}
