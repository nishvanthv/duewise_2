package com.duewise.backend.routes

import com.duewise.backend.config.GmailWatchConfig
import com.duewise.backend.db.DueItemCloudRepository
import com.duewise.backend.db.FleetHealthSnapshot
import com.duewise.backend.db.MonitoringRepository
import com.duewise.backend.gmail.GmailHistorySyncService
import com.duewise.backend.gmail.GmailWatchService
import com.duewise.backend.monitoring.SyncMetricsRegistry
import com.duewise.backend.monitoring.SyncRuntimeMetricsSnapshot
import com.duewise.backend.notifications.FcmPushService
import com.duewise.backend.notifications.PushEventType
import com.duewise.backend.security.GoogleOidcVerifier
import com.duewise.backend.security.InternalForbiddenException
import com.duewise.backend.security.InternalUnauthorizedException
import com.duewise.backend.security.VerifiedInternalCaller
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.path
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.UUID

@Serializable
data class PubSubPushEnvelope(
    val message: PubSubPushMessage? = null,
    val subscription: String? = null
)

@Serializable
data class PubSubPushMessage(
    val data: String? = null,
    val messageId: String? = null,
    val publishTime: String? = null,
    val attributes: Map<String, String> = emptyMap()
)

@Serializable
data class WebhookResponse(
    val status: String,
    val messageId: String,
    val accountsProcessed: Int = 0,
    val messagesScanned: Int = 0,
    val itemsUpserted: Int = 0,
    val expiredHistoryRecoveries: Int = 0,
    val errorDetail: String? = null
)

@Serializable
data class RenewWatchRequest(
    val forceAll: Boolean = false
)

@Serializable
data class WatchRegistrationDto(
    val accountId: String,
    val status: String,
    val expirationAt: String? = null,
    val historyId: Long? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null
)

@Serializable
data class WatchRenewalBatchResponse(
    val checked: Int,
    val renewed: Int,
    val reauthRequired: Int,
    val failed: Int,
    val results: List<WatchRegistrationDto>
)

@Serializable
data class ProcessJobsRequest(
    val jobId: String? = null,
    val limit: Int = 25
)

@Serializable
data class RetrySweepResponse(
    val checked: Int,
    val succeeded: Int,
    val rescheduled: Int,
    val failed: Int,
    val results: List<SyncResultDto>
)

@Serializable
data class RuntimeMetricsDto(
    val webhooksReceived: Long,
    val webhooksProcessed: Long,
    val webhooksDuplicateIgnored: Long,
    val webhooksStaleIgnored: Long,
    val webhooksUnauthorized: Long,
    val webhooksFailed: Long,
    val historySyncsSucceeded: Long,
    val historySyncsFailed: Long,
    val historyExpiredRecoveries: Long,
    val historyMessagesScanned: Long,
    val historyItemsUpserted: Long,
    val watchesRegistered: Long,
    val watchesRenewed: Long,
    val watchesFailed: Long,
    val syncJobRetriesScheduled: Long,
    val syncJobsDeadLettered: Long
)

@Serializable
data class FleetHealthDto(
    val activeGmailAccounts: Long,
    val reauthRequiredAccounts: Long,
    val watchesExpiringOrMissing: Long,
    val pendingSyncJobs: Long,
    val runningSyncJobs: Long,
    val failedSyncJobs: Long,
    val recentNotificationCounts: Map<String, Long>
)

@Serializable
data class MonitoringMetricsResponse(
    val status: String,
    val timestamp: String,
    val runtime: RuntimeMetricsDto,
    val fleet: FleetHealthDto
)

private val internalJson = Json { ignoreUnknownKeys = true }
private val notificationEmailRegex = Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""")

@Serializable
data class DueReminderSweepRequest(
    val lookaheadHours: Long = 48L
)

@Serializable
data class DueReminderSweepResponse(
    val usersMatched: Int,
    val notificationsSent: Int
)

fun Route.internalGmailRoutes(
    oidcVerifier: GoogleOidcVerifier,
    watchConfig: GmailWatchConfig,
    watchService: GmailWatchService,
    historySyncService: GmailHistorySyncService,
    monitoringRepository: MonitoringRepository,
    metricsRegistry: SyncMetricsRegistry,
    dueItemRepository: DueItemCloudRepository? = null,
    fcmPushService: FcmPushService? = null
) {
    route("/internal") {
        post("/gmail/webhook") {
            call.requireVerifiedInternalCaller(oidcVerifier, metricsRegistry) ?: return@post

            val rawBody = call.receiveText()
            val envelope = runCatching { internalJson.decodeFromString<PubSubPushEnvelope>(rawBody) }.getOrNull()
            val message = envelope?.message
            val pubsubMessageId = message?.messageId?.trim().orEmpty()
            val encodedData = message?.data?.trim().orEmpty()

            if (pubsubMessageId.isBlank() || encodedData.isBlank()) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ApiErrorResponse("invalid_pubsub_envelope", "Pub/Sub message.messageId and message.data are required.")
                )
                return@post
            }

            val decodedNotification = decodeGmailNotificationData(encodedData)
            if (decodedNotification == null) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ApiErrorResponse(
                        "invalid_gmail_notification_data",
                        "Pub/Sub message.data must decode to JSON containing valid emailAddress and historyId."
                    )
                )
                return@post
            }

            // Notifications strictly trigger Gmail API retrieval — never parsed as email contents.
            val outcome = historySyncService.processPubSubNotification(
                pubsubMessageId = pubsubMessageId,
                gmailEmail = decodedNotification.first,
                incomingHistoryId = decodedNotification.second,
                subscriptionName = envelope?.subscription
            )

            val status = HttpStatusCode.fromValue(outcome.httpStatusCode)
            call.respond(
                status,
                WebhookResponse(
                    status = outcome.status,
                    messageId = pubsubMessageId,
                    accountsProcessed = outcome.accountsProcessed,
                    messagesScanned = outcome.messagesScanned,
                    itemsUpserted = outcome.itemsUpserted,
                    expiredHistoryRecoveries = outcome.expiredHistoryRecoveries,
                    errorDetail = outcome.errorDetail
                )
            )
        }

        post("/gmail/renew-watch") {
            call.requireVerifiedInternalCaller(oidcVerifier, metricsRegistry) ?: return@post

            val rawBody = call.receiveText().trim()
            val req = if (rawBody.isEmpty()) {
                RenewWatchRequest()
            } else {
                runCatching { internalJson.decodeFromString<RenewWatchRequest>(rawBody) }
                    .getOrElse {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ApiErrorResponse("invalid_json", "Malformed JSON request body.")
                        )
                        return@post
                    }
            }

            val batch = watchService.renewExpiringWatches(forceAll = req.forceAll)
            call.respond(
                HttpStatusCode.OK,
                WatchRenewalBatchResponse(
                    checked = batch.checked,
                    renewed = batch.renewed,
                    reauthRequired = batch.reauthRequired,
                    failed = batch.failed,
                    results = batch.results.map { item ->
                        WatchRegistrationDto(
                            accountId = item.accountId.toString(),
                            status = item.status,
                            expirationAt = item.expirationAt?.toString(),
                            historyId = item.historyId,
                            errorCode = item.errorCode,
                            errorMessage = item.errorMessage
                        )
                    }
                )
            )
        }

        post("/gmail/process") {
            call.requireVerifiedInternalCaller(oidcVerifier, metricsRegistry) ?: return@post

            val rawBody = call.receiveText().trim()
            val req = if (rawBody.isEmpty()) {
                ProcessJobsRequest()
            } else {
                runCatching { internalJson.decodeFromString<ProcessJobsRequest>(rawBody) }
                    .getOrElse {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ApiErrorResponse("invalid_json", "Malformed JSON request body.")
                        )
                        return@post
                    }
            }

            val specificJobId = if (!req.jobId.isNullOrBlank()) {
                runCatching { UUID.fromString(req.jobId.trim()) }.getOrNull() ?: run {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_job_id", "jobId must be a valid UUID.")
                    )
                    return@post
                }
            } else {
                null
            }

            val sweep = historySyncService.processPendingRetries(
                specificJobId = specificJobId,
                limit = req.limit.coerceIn(1, 100)
            )

            call.respond(
                HttpStatusCode.OK,
                RetrySweepResponse(
                    checked = sweep.checked,
                    succeeded = sweep.succeeded,
                    rescheduled = sweep.rescheduled,
                    failed = sweep.failed,
                    results = sweep.jobResults.map { it.toDto() }
                )
            )
        }

        get("/monitoring/metrics") {
            call.requireVerifiedInternalCaller(oidcVerifier, metricsRegistry) ?: return@get

            val threshold = Instant.now().plusSeconds(watchConfig.renewBeforeHours * 3_600L)
            val fleet = monitoringRepository.getFleetHealthSnapshot(watchRenewThreshold = threshold)

            val wantsPrometheus = call.request.queryParameters["format"]?.equals("prometheus", ignoreCase = true) == true ||
                (call.request.headers[HttpHeaders.Accept]?.contains("text/plain", ignoreCase = true) == true &&
                    call.request.headers[HttpHeaders.Accept]?.contains("application/json", ignoreCase = true) != true)

            if (wantsPrometheus) {
                call.respondText(
                    text = metricsRegistry.toPrometheusText(fleet),
                    contentType = ContentType.Text.Plain,
                    status = HttpStatusCode.OK
                )
            } else {
                call.respond(
                    HttpStatusCode.OK,
                    MonitoringMetricsResponse(
                        status = if (fleet.failedSyncJobs > 0L || fleet.reauthRequiredAccounts > 0L) "ATTENTION" else "HEALTHY",
                        timestamp = Instant.now().toString(),
                        runtime = metricsRegistry.snapshot().toDto(),
                        fleet = fleet.toDto()
                    )
                )
            }
        }

        post("/notifications/due-reminders") {
            call.requireVerifiedInternalCaller(oidcVerifier, metricsRegistry) ?: return@post
            val rawBody = call.receiveText().trim()
            val req = if (rawBody.isEmpty()) {
                DueReminderSweepRequest()
            } else {
                runCatching { internalJson.decodeFromString<DueReminderSweepRequest>(rawBody) }
                    .getOrDefault(DueReminderSweepRequest())
            }
            val nowMs = System.currentTimeMillis()
            val windowEndMs = nowMs + req.lookaheadHours.coerceIn(1L, 168L) * 3_600_000L
            val countsByUser = dueItemRepository?.findUsersWithUpcomingDues(nowMs, windowEndMs).orEmpty()
            var sent = 0
            if (fcmPushService != null) {
                for ((userId, count) in countsByUser) {
                    sent += fcmPushService.notifyUser(
                        userId = userId,
                        eventType = PushEventType.DUE_REMINDER,
                        dueCount = count
                    )
                }
            }
            call.respond(
                HttpStatusCode.OK,
                DueReminderSweepResponse(
                    usersMatched = countsByUser.size,
                    notificationsSent = sent
                )
            )
        }
    }
}

private suspend fun ApplicationCall.requireVerifiedInternalCaller(
    oidcVerifier: GoogleOidcVerifier,
    metricsRegistry: SyncMetricsRegistry
): VerifiedInternalCaller? {
    val verificationToken = request.queryParameters["token"]
        ?: request.headers["X-PubSub-Verification-Token"]
    return try {
        oidcVerifier.verifyRequest(
            authorizationHeader = request.headers[HttpHeaders.Authorization],
            requestPath = request.path(),
            verificationTokenParam = verificationToken
        )
    } catch (unauth: InternalUnauthorizedException) {
        metricsRegistry.incWebhookUnauthorized()
        respond(
            HttpStatusCode.Unauthorized,
            ApiErrorResponse("internal_unauthorized", unauth.message ?: "Unauthorized internal request.")
        )
        null
    } catch (forbidden: InternalForbiddenException) {
        metricsRegistry.incWebhookUnauthorized()
        respond(
            HttpStatusCode.Forbidden,
            ApiErrorResponse("internal_forbidden", forbidden.message ?: "Forbidden internal request.")
        )
        null
    }
}

internal fun decodeGmailNotificationData(encodedData: String): Pair<String, Long>? {
    val decodedBytes = runCatching { Base64.getDecoder().decode(encodedData) }.getOrNull()
        ?: runCatching { Base64.getUrlDecoder().decode(encodedData) }.getOrNull()
        ?: return null
    val rawJson = String(decodedBytes, StandardCharsets.UTF_8)
    val obj = runCatching { internalJson.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
        ?: return null

    val email = (obj["emailAddress"] as? JsonPrimitive)?.content?.trim()?.lowercase().orEmpty()
    val historyId = runCatching { obj["historyId"]?.jsonPrimitive?.content?.trim()?.toLong() }.getOrNull()

    if (!notificationEmailRegex.matches(email) || historyId == null || historyId <= 0L) {
        return null
    }
    return email to historyId
}

private fun SyncRuntimeMetricsSnapshot.toDto(): RuntimeMetricsDto {
    return RuntimeMetricsDto(
        webhooksReceived = webhooksReceived,
        webhooksProcessed = webhooksProcessed,
        webhooksDuplicateIgnored = webhooksDuplicateIgnored,
        webhooksStaleIgnored = webhooksStaleIgnored,
        webhooksUnauthorized = webhooksUnauthorized,
        webhooksFailed = webhooksFailed,
        historySyncsSucceeded = historySyncsSucceeded,
        historySyncsFailed = historySyncsFailed,
        historyExpiredRecoveries = historyExpiredRecoveries,
        historyMessagesScanned = historyMessagesScanned,
        historyItemsUpserted = historyItemsUpserted,
        watchesRegistered = watchesRegistered,
        watchesRenewed = watchesRenewed,
        watchesFailed = watchesFailed,
        syncJobRetriesScheduled = syncJobRetriesScheduled,
        syncJobsDeadLettered = syncJobsDeadLettered
    )
}

private fun FleetHealthSnapshot.toDto(): FleetHealthDto {
    return FleetHealthDto(
        activeGmailAccounts = activeGmailAccounts,
        reauthRequiredAccounts = reauthRequiredAccounts,
        watchesExpiringOrMissing = watchesExpiringOrMissing,
        pendingSyncJobs = pendingSyncJobs,
        runningSyncJobs = runningSyncJobs,
        failedSyncJobs = failedSyncJobs,
        recentNotificationCounts = recentNotificationCounts
    )
}
