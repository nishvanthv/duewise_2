package com.duewise.backend.gmail

import com.duewise.backend.config.GmailSyncConfig
import com.duewise.backend.db.AuditLogRepository
import com.duewise.backend.db.CandidateSyncInput
import com.duewise.backend.db.DueItemCloudRepository
import com.duewise.backend.db.GmailAccountRepository
import com.duewise.backend.db.ProcessedMessageRef
import com.duewise.backend.db.SyncJobRecord
import com.duewise.backend.db.SyncJobRepository
import com.duewise.backend.db.UserRepository
import com.duewise.backend.notifications.FcmPushService
import com.duewise.backend.notifications.PushEventType
import com.duewise.engine.mime.GmailMimeExtractor
import com.duewise.engine.models.ParsedTransactionCandidate
import com.duewise.engine.models.SourceType
import com.duewise.engine.parser.OnDeviceTransactionParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class SyncExecutionResult(
    val jobId: UUID,
    val accountId: UUID,
    val status: String,
    val messagesListed: Int,
    val newMessagesInspected: Int,
    val itemsUpserted: Int,
    val lastHistoryId: Long?,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val recoveredFromExpiredHistory: Boolean = false,
    val retryable: Boolean = false
)

class GmailInitialSyncService(
    private val syncConfig: GmailSyncConfig,
    private val userRepository: UserRepository,
    private val accountRepository: GmailAccountRepository,
    private val syncJobRepository: SyncJobRepository,
    private val dueItemRepository: DueItemCloudRepository,
    private val auditLogRepository: AuditLogRepository,
    private val tokenProvider: GmailAccessTokenProvider,
    private val gmailApiClient: GmailApiClient,
    private val rateLimiter: GmailRateLimiter,
    private val watchService: GmailWatchService? = null,
    private val autoRegisterWatchOnSync: Boolean = true,
    private val fcmPushService: FcmPushService? = null,
    private val syncLockRegistry: SyncLockRegistry = SyncLockRegistry()
) {
    private val logger = LoggerFactory.getLogger(GmailInitialSyncService::class.java)

    suspend fun runSyncForAccount(
        userId: UUID,
        accountId: UUID,
        jobType: String = "INITIAL",
        idempotencyKey: String = "${jobType.lowercase()}_${accountId}_${System.currentTimeMillis()}"
    ): SyncExecutionResult {
        return syncLockRegistry.accountLock(accountId).withLock {
            val account = accountRepository.findActiveForUser(userId, accountId)
                ?: throw IllegalArgumentException("Active Gmail account not found for user.")
            val user = userRepository.findActiveById(userId)
                ?: throw IllegalArgumentException("Active user not found.")

            val job = syncJobRepository.createOrReuseJob(
                userId = userId,
                gmailAccountId = accountId,
                jobType = jobType,
                idempotencyKey = idempotencyKey
            )

            executeJob(
                job = job,
                accountEmail = account.gmailEmail,
                allInboxScanEnabled = account.allInboxScanEnabled,
                userTimezone = user.timezone,
                defaultCurrency = user.defaultCurrency
            )
        }
    }

    suspend fun executeJob(
        job: SyncJobRecord,
        accountEmail: String,
        allInboxScanEnabled: Boolean,
        userTimezone: String,
        defaultCurrency: String
    ): SyncExecutionResult {
        val userId = job.userId
        val accountId = job.gmailAccountId
        syncJobRepository.markRunning(job.id, accountId)

        return try {
            val profile = executeGmailCall(userId, accountId) { token ->
                gmailApiClient.getProfile(token)
            }
            var maxHistoryId = profile.historyId.toLongOrNull()

            val queries = buildSearchQueries(allInboxScanEnabled)
            val discoveredMessageIds = linkedSetOf<String>()

            var listTruncated = false
            for (query in queries) {
                var pageToken: String? = null
                var pageCount = 0
                do {
                    val page = executeGmailCall(userId, accountId) { token ->
                        gmailApiClient.listMessages(
                            accessToken = token,
                            query = query,
                            maxResults = syncConfig.pageSize,
                            pageToken = pageToken,
                            includeSpamTrash = false
                        )
                    }
                    page.messages.orEmpty().forEach { ref ->
                        if (ref.id.isNotBlank()) {
                            discoveredMessageIds.add(ref.id)
                        }
                    }
                    pageToken = page.nextPageToken?.takeIf { it.isNotBlank() }
                    pageCount++
                } while (pageToken != null && pageCount < syncConfig.maxPagesPerQuery)
                if (pageToken != null) {
                    listTruncated = true
                    logger.warn(
                        "Initial/full Gmail list truncated at maxPagesPerQuery={} for account={} query='{}'",
                        syncConfig.maxPagesPerQuery,
                        accountId,
                        query
                    )
                }
            }

            val knownMessageIds = syncJobRepository.findKnownMessageIds(accountId, discoveredMessageIds)
            val pendingMessageIds = discoveredMessageIds.filterNot { it in knownMessageIds }

            val userZone = TimeZone.getTimeZone(userTimezone)
            val candidateInputs = mutableListOf<CandidateSyncInput>()
            var inspectedCount = 0

            for (batch in pendingMessageIds.chunked(syncConfig.batchConcurrency)) {
                val details = coroutineScope {
                    batch.map { msgId ->
                        async {
                            runCatching {
                                executeGmailCall(userId, accountId) { token ->
                                    gmailApiClient.getMessage(accessToken = token, messageId = msgId, format = "full")
                                }
                            }.onFailure { ex ->
                                if (ex is OAuthTokenRevokedException ||
                                    ex is GmailPermissionException ||
                                    ex is CancellationException
                                ) {
                                    throw ex
                                }
                                logger.warn("Skipping message {} for account {}: {}", msgId, accountId, ex.message)
                            }.getOrNull()
                        }
                    }.awaitAll()
                }

                for (detail in details) {
                    if (detail == null) continue
                    inspectedCount++
                    val msgHistory = detail.historyId?.toLongOrNull()
                    if (msgHistory != null) {
                        maxHistoryId = maxOf(maxHistoryId ?: 0L, msgHistory)
                    }

                    val parsed = parseMessageTransiently(
                        detail = detail,
                        accountEmail = accountEmail,
                        defaultCurrency = defaultCurrency,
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
                userId = userId,
                gmailAccountId = accountId,
                userZoneId = userTimezone,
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
            syncJobRepository.recordMessageRefs(userId, accountId, processedRefs)

            val upsertedCount = upsertResults.count { it.wasCreatedOrUpdated }
            syncJobRepository.markSucceeded(
                jobId = job.id,
                accountId = accountId,
                historyId = maxHistoryId,
                messagesScanned = inspectedCount,
                itemsUpserted = upsertedCount
            )

            auditLogRepository.record(
                userId = userId,
                gmailAccountId = accountId,
                action = "GMAIL_SYNC_COMPLETED",
                actor = "SYSTEM",
                metadataJson = AuditLogRepository.buildMetadata(
                    "jobType" to job.jobType,
                    "listed" to discoveredMessageIds.size,
                    "inspected" to inspectedCount,
                    "upserted" to upsertedCount,
                    "truncated" to listTruncated
                )
            )

            if (autoRegisterWatchOnSync && watchService != null) {
                val watchResult = watchService.ensureWatchRegistered(userId = userId, accountId = accountId)
                watchResult.historyId?.let { watchHistoryId ->
                    maxHistoryId = maxOf(maxHistoryId ?: 0L, watchHistoryId)
                }
            }

            if (upsertedCount > 0) {
                fcmPushService?.notifyUser(
                    userId = userId,
                    eventType = PushEventType.NEW_BILLS_DETECTED,
                    accountId = accountId,
                    itemsUpserted = upsertedCount,
                    messagesScanned = inspectedCount
                )
            } else {
                fcmPushService?.notifyUser(
                    userId = userId,
                    eventType = PushEventType.SYNC_COMPLETED,
                    accountId = accountId,
                    itemsUpserted = 0,
                    messagesScanned = inspectedCount
                )
            }

            SyncExecutionResult(
                jobId = job.id,
                accountId = accountId,
                status = "SUCCEEDED",
                messagesListed = discoveredMessageIds.size,
                newMessagesInspected = inspectedCount,
                itemsUpserted = upsertedCount,
                lastHistoryId = maxHistoryId
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (revoked: OAuthTokenRevokedException) {
            syncJobRepository.markFailed(
                jobId = job.id,
                accountId = accountId,
                errorCode = "invalid_grant",
                errorMessage = revoked.message ?: "OAuth refresh token revoked"
            )
            auditLogRepository.record(
                userId = userId,
                gmailAccountId = accountId,
                action = "GMAIL_SYNC_FAILED",
                actor = "SYSTEM",
                metadataJson = """{"errorCode":"invalid_grant"}"""
            )
            fcmPushService?.notifyUser(
                userId = userId,
                eventType = PushEventType.GMAIL_AUTH_ERROR,
                accountId = accountId,
                errorCode = "invalid_grant"
            )
            SyncExecutionResult(
                jobId = job.id,
                accountId = accountId,
                status = "FAILED",
                messagesListed = 0,
                newMessagesInspected = 0,
                itemsUpserted = 0,
                lastHistoryId = null,
                errorCode = "invalid_grant",
                errorMessage = revoked.message
            )
        } catch (perm: GmailPermissionException) {
            accountRepository.markTokenStatus(
                accountId = accountId,
                tokenStatus = "REAUTH_REQUIRED",
                accountStatus = "REAUTH_REQUIRED",
                errorCode = perm.reason,
                errorMessage = perm.message
            )
            syncJobRepository.markFailed(
                jobId = job.id,
                accountId = accountId,
                errorCode = perm.reason,
                errorMessage = perm.message ?: "Insufficient Gmail permissions"
            )
            fcmPushService?.notifyUser(
                userId = userId,
                eventType = PushEventType.GMAIL_AUTH_ERROR,
                accountId = accountId,
                errorCode = perm.reason
            )
            SyncExecutionResult(
                jobId = job.id,
                accountId = accountId,
                status = "FAILED",
                messagesListed = 0,
                newMessagesInspected = 0,
                itemsUpserted = 0,
                lastHistoryId = null,
                errorCode = perm.reason,
                errorMessage = perm.message
            )
        } catch (ex: Exception) {
            val errCode = when (ex) {
                is GmailRateLimitException -> "rate_limited"
                is GmailApiException -> "gmail_http_${ex.statusCode}"
                else -> "sync_error"
            }
            logger.error("Gmail sync failed for account {} job {}", accountId, job.id, ex)
            syncJobRepository.markFailed(
                jobId = job.id,
                accountId = accountId,
                errorCode = errCode,
                errorMessage = ex.message ?: "Sync failed"
            )
            SyncExecutionResult(
                jobId = job.id,
                accountId = accountId,
                status = "FAILED",
                messagesListed = 0,
                newMessagesInspected = 0,
                itemsUpserted = 0,
                lastHistoryId = null,
                errorCode = errCode,
                errorMessage = ex.message
            )
        }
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

    internal fun parseMessageTransiently(
        detail: GmailMessageDetailResponse,
        accountEmail: String,
        defaultCurrency: String,
        userZone: TimeZone
    ): ParsedTransactionCandidate? {
        val headers = detail.payload?.headers.orEmpty()
        val subject = headers.firstOrNull { it.name.equals("Subject", ignoreCase = true) }?.value.orEmpty()
        val from = headers.firstOrNull { it.name.equals("From", ignoreCase = true) }?.value.orEmpty()
        val enginePayload = detail.payload?.toEngineMimePayload()
        val (primaryBody, secondaryBody) = GmailMimeExtractor.extractReadableBodies(enginePayload)

        val refMillis = detail.internalDate?.toLongOrNull() ?: System.currentTimeMillis()
        val senderLabel = if (from.isNotBlank()) "$from · $accountEmail" else accountEmail
        val snippet = detail.snippet.orEmpty()

        val primaryCombined = listOf(subject, primaryBody, snippet)
            .filter { it.isNotBlank() }
            .joinToString("\n")

        var parsed = OnDeviceTransactionParser.parse(
            rawText = primaryCombined,
            sender = senderLabel,
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = refMillis,
            defaultCurrency = defaultCurrency,
            externalMessageId = "${accountEmail}_${detail.id}",
            timeZone = userZone
        )

        if (parsed == null && secondaryBody.isNotBlank()) {
            val secondaryCombined = listOf(subject, secondaryBody, snippet)
                .filter { it.isNotBlank() }
                .joinToString("\n")
            parsed = OnDeviceTransactionParser.parse(
                rawText = secondaryCombined,
                sender = senderLabel,
                sourceType = SourceType.GMAIL,
                referenceTimeMillis = refMillis,
                defaultCurrency = defaultCurrency,
                externalMessageId = "${accountEmail}_${detail.id}",
                timeZone = userZone
            )
        }

        return parsed
    }

    companion object {
        fun buildSearchQueries(allInboxMode: Boolean): List<String> {
            return if (allInboxMode) {
                listOf(
                    "newer_than:30d",
                    "newer_than:90d (due OR bill OR statement OR invoice OR subscription OR renew OR autopay OR mandate OR emi OR \"cash on delivery\" OR cod OR payable OR payment)"
                )
            } else {
                listOf(
                    "newer_than:60d -category:promotions -category:social",
                    "newer_than:90d (due OR bill OR statement OR invoice OR subscription OR renew OR autopay OR mandate OR emi OR payable) -category:promotions -category:social"
                )
            }
        }
    }
}

/**
 * Coordinates background and awaited initial/manual Gmail sync runs safely across requests.
 */
class SyncCoordinatorService(
    private val initialSyncService: GmailInitialSyncService,
    private val syncJobRepository: SyncJobRepository
) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(SyncCoordinatorService::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<UUID, Job>()

    suspend fun triggerAsync(
        userId: UUID,
        accountId: UUID,
        jobType: String,
        idempotencyKey: String
    ): SyncJobRecord {
        val record = syncJobRepository.createOrReuseJob(
            userId = userId,
            gmailAccountId = accountId,
            jobType = jobType,
            idempotencyKey = idempotencyKey
        )

        val existing = activeJobs[accountId]
        if (existing == null || !existing.isActive) {
            val launched = scope.launch {
                try {
                    initialSyncService.runSyncForAccount(
                        userId = userId,
                        accountId = accountId,
                        jobType = jobType,
                        idempotencyKey = record.idempotencyKey
                    )
                } catch (ex: Exception) {
                    if (ex !is CancellationException) {
                        logger.error("Background sync job {} failed unexpectedly", record.id, ex)
                    }
                }
            }
            activeJobs[accountId] = launched
            launched.invokeOnCompletion { activeJobs.remove(accountId, launched) }
        }
        return record
    }

    suspend fun runAndAwait(
        userId: UUID,
        accountId: UUID,
        jobType: String,
        idempotencyKey: String
    ): SyncExecutionResult {
        return initialSyncService.runSyncForAccount(
            userId = userId,
            accountId = accountId,
            jobType = jobType,
            idempotencyKey = idempotencyKey
        )
    }

    suspend fun awaitActiveSyncs() {
        activeJobs.values.toList().forEach { job ->
            runCatching { job.join() }
        }
    }

    override fun close() {
        scope.cancel()
    }
}
