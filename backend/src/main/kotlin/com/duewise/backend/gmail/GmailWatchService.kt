package com.duewise.backend.gmail

import com.duewise.backend.config.GmailWatchConfig
import com.duewise.backend.db.AuditLogRepository
import com.duewise.backend.db.GmailAccountRepository
import com.duewise.backend.db.GmailAccountSummary
import com.duewise.backend.monitoring.SyncMetricsRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.UUID

data class WatchRegistrationResult(
    val accountId: UUID,
    val status: String, // REGISTERED, RENEWED, SKIPPED_NOT_CONFIGURED, REAUTH_REQUIRED, FAILED
    val expirationAt: Instant? = null,
    val historyId: Long? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null
)

data class WatchRenewalBatchResult(
    val checked: Int,
    val renewed: Int,
    val reauthRequired: Int,
    val failed: Int,
    val results: List<WatchRegistrationResult>
)

class GmailWatchService(
    private val watchConfig: GmailWatchConfig,
    private val accountRepository: GmailAccountRepository,
    private val auditLogRepository: AuditLogRepository,
    private val tokenProvider: GmailAccessTokenProvider,
    private val gmailApiClient: GmailApiClient,
    private val rateLimiter: GmailRateLimiter,
    private val metricsRegistry: SyncMetricsRegistry
) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(GmailWatchService::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var backgroundJob: Job? = null

    fun startBackgroundRenewalIfConfigured() {
        val intervalMinutes = watchConfig.backgroundRenewalIntervalMinutes
        if (!watchConfig.isConfigured || intervalMinutes <= 0L || backgroundJob?.isActive == true) {
            return
        }
        backgroundJob = scope.launch {
            val intervalMs = intervalMinutes * 60_000L
            while (isActive) {
                delay(intervalMs)
                runCatching { renewExpiringWatches(forceAll = false) }
                    .onFailure { ex ->
                        if (ex is CancellationException) throw ex
                        logger.warn("Background Gmail watch renewal sweep failed: {}", ex.message)
                    }
            }
        }
    }

    suspend fun ensureWatchRegistered(
        userId: UUID,
        accountId: UUID,
        isRenewal: Boolean = false
    ): WatchRegistrationResult {
        val topicName = watchConfig.pubsubTopicName?.takeIf { it.isNotBlank() }
            ?: return WatchRegistrationResult(accountId = accountId, status = "SKIPPED_NOT_CONFIGURED")

        val account = accountRepository.findActiveForUser(userId, accountId)
            ?: return WatchRegistrationResult(
                accountId = accountId,
                status = "FAILED",
                errorCode = "account_not_found",
                errorMessage = "Active Gmail account not found."
            )

        return registerWatchForAccount(account, topicName, isRenewal)
    }

    suspend fun renewExpiringWatches(forceAll: Boolean = false): WatchRenewalBatchResult {
        val topicName = watchConfig.pubsubTopicName?.takeIf { it.isNotBlank() }
            ?: return WatchRenewalBatchResult(
                checked = 0,
                renewed = 0,
                reauthRequired = 0,
                failed = 0,
                results = emptyList()
            )

        val renewBefore = Instant.now().plusSeconds(watchConfig.renewBeforeHours * 3_600L)
        val candidates = accountRepository.listAccountsNeedingWatchRenewal(
            renewBefore = renewBefore,
            forceAll = forceAll
        )

        val results = mutableListOf<WatchRegistrationResult>()
        var renewedCount = 0
        var reauthCount = 0
        var failedCount = 0

        for (account in candidates) {
            val isRenewal = account.watchExpirationAt != null
            val res = registerWatchForAccount(account, topicName, isRenewal)
            results.add(res)
            when (res.status) {
                "REGISTERED", "RENEWED" -> renewedCount++
                "REAUTH_REQUIRED" -> reauthCount++
                else -> failedCount++
            }
        }

        return WatchRenewalBatchResult(
            checked = candidates.size,
            renewed = renewedCount,
            reauthRequired = reauthCount,
            failed = failedCount,
            results = results
        )
    }

    suspend fun stopWatchBestEffort(userId: UUID, accountId: UUID) {
        try {
            var accessToken = tokenProvider.getAccessToken(userId, accountId, forceRefresh = false)
            rateLimiter.execute(
                accountId = accountId,
                onUnauthorizedRefresh = {
                    accessToken = tokenProvider.getAccessToken(userId, accountId, forceRefresh = true)
                }
            ) {
                gmailApiClient.stopWatch(accessToken)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            logger.debug("Best-effort Gmail users.stop skipped for account {}: {}", accountId, ex.message)
        }
    }

    private suspend fun registerWatchForAccount(
        account: GmailAccountSummary,
        topicName: String,
        isRenewal: Boolean
    ): WatchRegistrationResult {
        val userId = account.userId
        val accountId = account.id
        val (labelIds, behavior) = if (account.allInboxScanEnabled) {
            null to null
        } else {
            listOf("INBOX") to "INCLUDE"
        }

        return try {
            var accessToken = tokenProvider.getAccessToken(userId, accountId, forceRefresh = false)
            val watchResponse = rateLimiter.execute(
                accountId = accountId,
                onUnauthorizedRefresh = {
                    accessToken = tokenProvider.getAccessToken(userId, accountId, forceRefresh = true)
                }
            ) {
                gmailApiClient.watchMailbox(
                    accessToken = accessToken,
                    topicName = topicName,
                    labelIds = labelIds,
                    labelFilterBehavior = behavior
                )
            }

            val expirationMs = watchResponse.expiration.toLongOrNull()
                ?: (System.currentTimeMillis() + 7L * 24L * 3600_000L)
            val expirationAt = Instant.ofEpochMilli(expirationMs)
            val historyId = watchResponse.historyId.toLongOrNull()

            accountRepository.updateWatchSuccess(
                accountId = accountId,
                topicName = topicName,
                expirationAt = expirationAt,
                historyId = historyId
            )

            if (isRenewal) {
                metricsRegistry.incWatchRenewed()
            } else {
                metricsRegistry.incWatchRegistered()
            }

            auditLogRepository.record(
                userId = userId,
                gmailAccountId = accountId,
                action = if (isRenewal) "GMAIL_WATCH_RENEWED" else "GMAIL_WATCH_REGISTERED",
                actor = "SYSTEM",
                metadataJson = """{"expirationAt":"$expirationAt","historyId":${historyId ?: "null"}}"""
            )

            WatchRegistrationResult(
                accountId = accountId,
                status = if (isRenewal) "RENEWED" else "REGISTERED",
                expirationAt = expirationAt,
                historyId = historyId
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (revoked: OAuthTokenRevokedException) {
            metricsRegistry.incWatchFailed()
            accountRepository.updateWatchError(accountId, "invalid_grant: ${revoked.message}")
            WatchRegistrationResult(
                accountId = accountId,
                status = "REAUTH_REQUIRED",
                errorCode = "invalid_grant",
                errorMessage = revoked.message
            )
        } catch (perm: GmailPermissionException) {
            metricsRegistry.incWatchFailed()
            accountRepository.markTokenStatus(
                accountId = accountId,
                tokenStatus = "REAUTH_REQUIRED",
                accountStatus = "REAUTH_REQUIRED",
                errorCode = perm.reason,
                errorMessage = perm.message
            )
            accountRepository.updateWatchError(accountId, "${perm.reason}: ${perm.message}")
            WatchRegistrationResult(
                accountId = accountId,
                status = "REAUTH_REQUIRED",
                errorCode = perm.reason,
                errorMessage = perm.message
            )
        } catch (ex: Exception) {
            metricsRegistry.incWatchFailed()
            val code = when (ex) {
                is GmailRateLimitException -> "rate_limited"
                is GmailApiException -> "gmail_http_${ex.statusCode}"
                else -> "watch_error"
            }
            val msg = ex.message ?: "Failed to register Gmail watch"
            accountRepository.updateWatchError(accountId, "$code: $msg")
            logger.warn("Gmail watch failed for account {}: {}", accountId, msg)
            WatchRegistrationResult(
                accountId = accountId,
                status = "FAILED",
                errorCode = code,
                errorMessage = msg
            )
        }
    }

    override fun close() {
        scope.cancel()
    }
}
