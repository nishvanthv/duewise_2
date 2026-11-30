package com.duewise.backend.gmail

import com.duewise.engine.models.MimeBody
import com.duewise.engine.models.MimeHeader
import com.duewise.engine.models.MimePayload
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class GmailProfileResponse(
    val emailAddress: String = "",
    val messagesTotal: Long = 0L,
    val threadsTotal: Long = 0L,
    val historyId: String = ""
)

@Serializable
data class GmailWatchRequest(
    val topicName: String,
    val labelIds: List<String>? = null,
    val labelFilterBehavior: String? = null
)

@Serializable
data class GmailWatchResponse(
    val historyId: String = "",
    val expiration: String = ""
)

@Serializable
data class GmailHistoryListResponse(
    val history: List<GmailHistoryRecordDto>? = null,
    val nextPageToken: String? = null,
    val historyId: String? = null
)

@Serializable
data class GmailHistoryRecordDto(
    val id: String = "",
    val messages: List<GmailMessageRefDto>? = null,
    val messagesAdded: List<GmailHistoryMessageAddedDto>? = null
)

@Serializable
data class GmailHistoryMessageAddedDto(
    val message: GmailMessageRefDto? = null
)

@Serializable
data class GmailMessageListResponse(
    val messages: List<GmailMessageRefDto>? = null,
    val nextPageToken: String? = null,
    val resultSizeEstimate: Int? = null
)

@Serializable
data class GmailMessageRefDto(
    val id: String,
    val threadId: String? = null,
    val labelIds: List<String>? = null
)

@Serializable
data class GmailMessageDetailResponse(
    val id: String,
    val threadId: String? = null,
    val historyId: String? = null,
    val internalDate: String? = null,
    val snippet: String? = null,
    val payload: GmailPayloadDto? = null
)

@Serializable
data class GmailPayloadDto(
    val mimeType: String? = null,
    val headers: List<GmailHeaderDto>? = null,
    val body: GmailBodyDto? = null,
    val parts: List<GmailPayloadDto>? = null
) {
    fun toEngineMimePayload(): MimePayload {
        return MimePayload(
            mimeType = mimeType,
            headers = headers.orEmpty().map { MimeHeader(it.name, it.value) },
            body = body?.let { MimeBody(it.data) },
            parts = parts.orEmpty().map { it.toEngineMimePayload() }
        )
    }
}

@Serializable
data class GmailHeaderDto(
    val name: String,
    val value: String
)

@Serializable
data class GmailBodyDto(
    val data: String? = null
)

@Serializable
private data class GmailErrorEnvelope(
    val error: GmailErrorBody? = null
)

@Serializable
private data class GmailErrorBody(
    val code: Int? = null,
    val message: String? = null,
    val errors: List<GmailErrorReason>? = null
)

@Serializable
private data class GmailErrorReason(
    val reason: String? = null,
    val message: String? = null
)

class GmailApiClient(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://gmail.googleapis.com",
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val normalizedBase = baseUrl.trimEnd('/')

    suspend fun getProfile(accessToken: String): GmailProfileResponse {
        val response = httpClient.get("$normalizedBase/gmail/v1/users/me/profile") {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
        }
        ensureSuccessOrThrow(response)
        return response.body()
    }

    suspend fun watchMailbox(
        accessToken: String,
        topicName: String,
        labelIds: List<String>? = null,
        labelFilterBehavior: String? = null
    ): GmailWatchResponse {
        val response = httpClient.post("$normalizedBase/gmail/v1/users/me/watch") {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
            contentType(ContentType.Application.Json)
            setBody(
                GmailWatchRequest(
                    topicName = topicName,
                    labelIds = labelIds?.takeIf { it.isNotEmpty() },
                    labelFilterBehavior = labelFilterBehavior?.takeIf { it.isNotBlank() }
                )
            )
        }
        ensureSuccessOrThrow(response)
        return response.body()
    }

    suspend fun stopWatch(accessToken: String) {
        val response = httpClient.post("$normalizedBase/gmail/v1/users/me/stop") {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
        }
        if (response.status == HttpStatusCode.NotFound) return
        ensureSuccessOrThrow(response)
    }

    suspend fun listHistory(
        accessToken: String,
        startHistoryId: Long,
        historyTypes: List<String> = listOf("messageAdded"),
        labelId: String? = null,
        maxResults: Int = 100,
        pageToken: String? = null
    ): GmailHistoryListResponse {
        val response = httpClient.get("$normalizedBase/gmail/v1/users/me/history") {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
            parameter("startHistoryId", startHistoryId.toString())
            historyTypes.forEach { type ->
                parameter("historyTypes", type)
            }
            if (!labelId.isNullOrBlank()) {
                parameter("labelId", labelId)
            }
            parameter("maxResults", maxResults.coerceIn(1, 500))
            if (!pageToken.isNullOrBlank()) {
                parameter("pageToken", pageToken)
            }
        }
        if (response.status == HttpStatusCode.NotFound) {
            throw GmailHistoryExpiredException("Gmail startHistoryId=$startHistoryId has expired or is invalid.")
        }
        ensureSuccessOrThrow(response)
        return response.body()
    }

    suspend fun listMessages(
        accessToken: String,
        query: String,
        maxResults: Int = 100,
        pageToken: String? = null,
        includeSpamTrash: Boolean = false
    ): GmailMessageListResponse {
        val response = httpClient.get("$normalizedBase/gmail/v1/users/me/messages") {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
            parameter("q", query)
            parameter("maxResults", maxResults.coerceIn(1, 500))
            parameter("includeSpamTrash", includeSpamTrash)
            if (!pageToken.isNullOrBlank()) {
                parameter("pageToken", pageToken)
            }
        }
        ensureSuccessOrThrow(response)
        return response.body()
    }

    suspend fun getMessage(
        accessToken: String,
        messageId: String,
        format: String = "full"
    ): GmailMessageDetailResponse {
        val response = httpClient.get("$normalizedBase/gmail/v1/users/me/messages/$messageId") {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
            parameter("format", format)
        }
        if (response.status == HttpStatusCode.NotFound) {
            throw GmailMessageNotFoundException("Gmail message '$messageId' no longer exists.")
        }
        ensureSuccessOrThrow(response)
        return response.body()
    }

    private suspend fun ensureSuccessOrThrow(response: HttpResponse) {
        if (response.status.isSuccess()) return

        val statusCode = response.status.value
        val rawBody = runCatching { response.bodyAsText() }.getOrDefault("")
        val parsed = runCatching { json.decodeFromString<GmailErrorEnvelope>(rawBody) }.getOrNull()
        val reason = parsed?.error?.errors?.firstOrNull()?.reason.orEmpty()
        val message = parsed?.error?.message ?: "Gmail API request failed with HTTP $statusCode"
        val retryAfter = response.headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()

        when (statusCode) {
            HttpStatusCode.Unauthorized.value -> throw GmailUnauthorizedException(message)
            HttpStatusCode.TooManyRequests.value -> throw GmailRateLimitException(statusCode, retryAfter, message)
            HttpStatusCode.Forbidden.value -> {
                if (reason in RATE_LIMIT_REASONS) {
                    throw GmailRateLimitException(statusCode, retryAfter, message)
                }
                throw GmailPermissionException(reason.ifBlank { "forbidden" }, message)
            }
            in 500..599 -> throw GmailTransientException(statusCode, message)
            else -> throw GmailApiException(statusCode, message)
        }
    }

    companion object {
        private val RATE_LIMIT_REASONS = setOf(
            "rateLimitExceeded",
            "userRateLimitExceeded",
            "quotaExceeded",
            "dailyLimitExceeded"
        )
    }
}
