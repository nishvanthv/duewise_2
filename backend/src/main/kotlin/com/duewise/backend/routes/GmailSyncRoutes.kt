package com.duewise.backend.routes

import com.duewise.backend.db.GmailAccountRepository
import com.duewise.backend.db.SyncJobRecord
import com.duewise.backend.db.SyncJobRepository
import com.duewise.backend.db.UserRepository
import com.duewise.backend.gmail.SyncCoordinatorService
import com.duewise.backend.gmail.SyncExecutionResult
import com.duewise.backend.security.JwtService
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class TriggerSyncRequest(
    val accountId: String? = null
)

@Serializable
data class SyncJobDto(
    val id: String,
    val gmailAccountId: String,
    val jobType: String,
    val status: String,
    val attemptCount: Int,
    val messagesScanned: Int,
    val itemsUpserted: Int,
    val lastError: String? = null,
    val startedAt: String? = null,
    val finishedAt: String? = null,
    val createdAt: String
)

@Serializable
data class SyncResultDto(
    val jobId: String,
    val accountId: String,
    val status: String,
    val messagesListed: Int,
    val newMessagesInspected: Int,
    val itemsUpserted: Int,
    val lastHistoryId: Long? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val recoveredFromExpiredHistory: Boolean = false,
    val retryable: Boolean = false
)

@Serializable
data class GmailSyncTriggerResponse(
    val mode: String,
    val jobs: List<SyncJobDto> = emptyList(),
    val results: List<SyncResultDto> = emptyList()
)

@Serializable
data class GmailSyncStatusResponse(
    val accounts: List<GmailAccountDto>,
    val recentJobs: List<SyncJobDto>
)

private val syncRequestJson = Json { ignoreUnknownKeys = true }

fun Route.gmailSyncRoutes(
    userRepository: UserRepository,
    accountRepository: GmailAccountRepository,
    syncJobRepository: SyncJobRepository,
    syncCoordinatorService: SyncCoordinatorService,
    jwtService: JwtService
) {
    route("/gmail/sync") {
        authenticate("auth-jwt") {
            post {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@post
                val rawBody = call.receiveText().trim()
                val req = if (rawBody.isEmpty()) {
                    TriggerSyncRequest()
                } else {
                    runCatching { syncRequestJson.decodeFromString<TriggerSyncRequest>(rawBody) }
                        .getOrElse {
                            call.respond(
                                HttpStatusCode.BadRequest,
                                ApiErrorResponse("invalid_json", "Malformed JSON request body.")
                            )
                            return@post
                        }
                }

                val targetAccounts = if (!req.accountId.isNullOrBlank()) {
                    val requestedId = runCatching { UUID.fromString(req.accountId.trim()) }.getOrNull()
                    if (requestedId == null) {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ApiErrorResponse("invalid_account_id", "accountId must be a valid UUID.")
                        )
                        return@post
                    }
                    val account = accountRepository.findActiveForUser(userId, requestedId)
                    if (account == null) {
                        call.respond(
                            HttpStatusCode.NotFound,
                            ApiErrorResponse("account_not_found", "Connected Gmail account not found.")
                        )
                        return@post
                    }
                    listOf(account)
                } else {
                    accountRepository.listActiveForUser(userId)
                }

                if (targetAccounts.isEmpty()) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse(
                            "no_connected_accounts",
                            "Connect at least one Gmail account before running a sync."
                        )
                    )
                    return@post
                }

                val waitForCompletion = call.request.queryParameters["wait"]?.toBooleanStrictOrNull() ?: false
                if (waitForCompletion) {
                    val results = targetAccounts.map { account ->
                        val jobType = if (account.lastHistoryId == null) "INITIAL" else "MANUAL"
                        val key = "${jobType.lowercase()}_${account.id}_${UUID.randomUUID()}"
                        syncCoordinatorService.runAndAwait(
                            userId = userId,
                            accountId = account.id,
                            jobType = jobType,
                            idempotencyKey = key
                        ).toDto()
                    }
                    call.respond(
                        HttpStatusCode.OK,
                        GmailSyncTriggerResponse(
                            mode = "SYNC",
                            results = results
                        )
                    )
                } else {
                    val jobs = targetAccounts.map { account ->
                        val jobType = if (account.lastHistoryId == null) "INITIAL" else "MANUAL"
                        val key = "${jobType.lowercase()}_${account.id}_${UUID.randomUUID()}"
                        syncCoordinatorService.triggerAsync(
                            userId = userId,
                            accountId = account.id,
                            jobType = jobType,
                            idempotencyKey = key
                        ).toDto()
                    }
                    call.respond(
                        HttpStatusCode.Accepted,
                        GmailSyncTriggerResponse(
                            mode = "ASYNC",
                            jobs = jobs
                        )
                    )
                }
            }

            get("/status") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@get
                val accounts = accountRepository.listActiveForUser(userId)
                val jobs = syncJobRepository.listRecentJobsForUser(userId, limit = 20)
                call.respond(
                    HttpStatusCode.OK,
                    GmailSyncStatusResponse(
                        accounts = accounts.map { it.toDto() },
                        recentJobs = jobs.map { it.toDto() }
                    )
                )
            }
        }
    }
}

private fun SyncJobRecord.toDto(): SyncJobDto {
    return SyncJobDto(
        id = id.toString(),
        gmailAccountId = gmailAccountId.toString(),
        jobType = jobType,
        status = status,
        attemptCount = attemptCount,
        messagesScanned = messagesScanned,
        itemsUpserted = itemsUpserted,
        lastError = lastError,
        startedAt = startedAt?.toString(),
        finishedAt = finishedAt?.toString(),
        createdAt = createdAt.toString()
    )
}

internal fun SyncExecutionResult.toDto(): SyncResultDto {
    return SyncResultDto(
        jobId = jobId.toString(),
        accountId = accountId.toString(),
        status = status,
        messagesListed = messagesListed,
        newMessagesInspected = newMessagesInspected,
        itemsUpserted = itemsUpserted,
        lastHistoryId = lastHistoryId,
        errorCode = errorCode,
        errorMessage = errorMessage,
        recoveredFromExpiredHistory = recoveredFromExpiredHistory,
        retryable = retryable
    )
}
