package com.duewise.backend.notifications

import com.duewise.backend.config.FcmConfig
import com.duewise.backend.db.DeviceRegistrationRecord
import com.duewise.backend.db.DeviceRepository
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.util.UUID

enum class PushEventType {
    NEW_BILLS_DETECTED,
    SYNC_COMPLETED,
    DUE_REMINDER,
    GMAIL_AUTH_ERROR,
    GMAIL_ACCOUNT_CONNECTED,
    GMAIL_ACCOUNT_DISCONNECTED
}

@Serializable
private data class MetadataTokenResponse(
    @SerialName("access_token") val accessToken: String
)

@Serializable
private data class FcmMessageEnvelope(
    val message: FcmMessagePayload
)

@Serializable
private data class FcmMessagePayload(
    val token: String,
    val data: Map<String, String>,
    val android: FcmAndroidConfig = FcmAndroidConfig()
)

@Serializable
private data class FcmAndroidConfig(
    val priority: String = "high"
)

class FcmPushService(
    private val fcmConfig: FcmConfig,
    private val deviceRepository: DeviceRepository,
    private val httpClient: HttpClient
) {
    private val logger = LoggerFactory.getLogger(FcmPushService::class.java)
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Dispatches privacy-preserving data-only FCM notifications (never including raw email bodies,
     * snippets, or PII) to active registered devices respecting per-category user preferences.
     */
    suspend fun notifyUser(
        userId: UUID,
        eventType: PushEventType,
        accountId: UUID? = null,
        itemsUpserted: Int = 0,
        messagesScanned: Int = 0,
        dueCount: Int = 0,
        errorCode: String? = null
    ): Int {
        if (!fcmConfig.isConfigured) return 0
        val devices = deviceRepository.listActiveDevicesForUser(userId)
            .filter { device -> device.wantsEvent(eventType) }
        if (devices.isEmpty()) return 0

        val accessToken = resolveAccessToken() ?: return 0
        val endpoint = fcmConfig.endpointOverride?.takeIf { it.isNotBlank() }
            ?: "https://fcm.googleapis.com/v1/projects/${fcmConfig.projectId}/messages:send"

        val dataMap = linkedMapOf(
            "eventType" to eventType.name,
            "itemsUpserted" to itemsUpserted.toString(),
            "messagesScanned" to messagesScanned.toString(),
            "dueCount" to dueCount.toString()
        )
        if (accountId != null) {
            dataMap["accountId"] = accountId.toString()
        }
        if (!errorCode.isNullOrBlank()) {
            dataMap["errorCode"] = errorCode.take(64)
        }

        var delivered = 0
        for (device in devices) {
            runCatching {
                val response = httpClient.post(endpoint) {
                    header(HttpHeaders.Authorization, "Bearer $accessToken")
                    contentType(ContentType.Application.Json)
                    setBody(
                        FcmMessageEnvelope(
                            message = FcmMessagePayload(
                                token = device.fcmToken,
                                data = dataMap
                            )
                        )
                    )
                }
                when {
                    response.status.value in 200..299 -> delivered++
                    response.status == HttpStatusCode.NotFound ||
                        response.bodyAsText().contains("UNREGISTERED", ignoreCase = true) -> {
                        logger.info("Revoking unregistered FCM token for user={}", userId)
                        deviceRepository.revokeTokenGlobally(device.fcmToken)
                    }
                    else -> {
                        logger.warn(
                            "FCM send failed status={} user={} event={}",
                            response.status.value,
                            userId,
                            eventType
                        )
                    }
                }
            }.onFailure { ex ->
                logger.warn("Best-effort FCM send error user={} event={}: {}", userId, eventType, ex.message)
            }
        }
        return delivered
    }

    private suspend fun resolveAccessToken(): String? {
        fcmConfig.accessTokenOverride?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            val response = httpClient.get(
                "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token"
            ) {
                header("Metadata-Flavor", "Google")
            }
            if (response.status.value in 200..299) {
                json.decodeFromString<MetadataTokenResponse>(response.body()).accessToken
            } else {
                null
            }
        }.getOrNull()
    }

    private fun DeviceRegistrationRecord.wantsEvent(eventType: PushEventType): Boolean {
        return when (eventType) {
            PushEventType.NEW_BILLS_DETECTED -> preferences.notifyNewBills
            PushEventType.DUE_REMINDER -> preferences.notifyDueReminders
            PushEventType.SYNC_COMPLETED,
            PushEventType.GMAIL_ACCOUNT_CONNECTED,
            PushEventType.GMAIL_ACCOUNT_DISCONNECTED -> preferences.notifySyncUpdates
            PushEventType.GMAIL_AUTH_ERROR -> preferences.notifyAuthAlerts
        }
    }
}
