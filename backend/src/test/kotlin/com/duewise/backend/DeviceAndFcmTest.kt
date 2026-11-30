package com.duewise.backend

import com.duewise.backend.config.FcmConfig
import com.duewise.backend.db.DeviceRegistrationsTable
import com.duewise.backend.notifications.PushEventType
import com.duewise.backend.routes.AuthResponse
import com.duewise.backend.routes.DeleteDeviceResponse
import com.duewise.backend.routes.DeviceNotificationPreferencesDto
import com.duewise.backend.routes.DeviceRegistrationDto
import com.duewise.backend.routes.DueItemsListResponse
import com.duewise.backend.routes.RegisterDeviceRequest
import com.duewise.backend.routes.RegisterRequest
import com.duewise.backend.routes.UpdateDevicePreferencesRequest
import com.duewise.backend.routes.UpdatePreferencesResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.selectAll
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DeviceAndFcmTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    @Test
    fun `device registration, preference updates, privacy-safe FCM push, and UNREGISTERED revocation work end to end`() = testApplication {
        val capturedFcmBodies = mutableListOf<String>()
        var forceUnregisteredOnToken: String? = null

        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            if (url.contains("fcm.googleapis.com")) {
                val bodyText = (request.body as? TextContent)?.text.orEmpty()
                capturedFcmBodies.add(bodyText)
                val unregisteredTarget = forceUnregisteredOnToken
                if (unregisteredTarget != null && bodyText.contains(unregisteredTarget)) {
                    respond(
                        content = """{"error":{"code":404,"status":"NOT_FOUND","details":[{"errorCode":"UNREGISTERED"}]}}""",
                        status = HttpStatusCode.NotFound,
                        headers = jsonHeaders
                    )
                } else {
                    respond(
                        content = """{"name":"projects/duewise-test/messages/msg-123"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
            } else {
                respond(content = """{}""", status = HttpStatusCode.NotFound, headers = jsonHeaders)
            }
        }

        val mockHttp = HttpClient(mockEngine) {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val config = TestSupport.createTestConfig().copy(
            fcm = FcmConfig(
                projectId = "duewise-test",
                accessTokenOverride = "fcm-test-bearer"
            )
        )
        val services = BackendServices.build(config = config, httpClientOverride = mockHttp)
        application { configureDueWiseBackend(services) }

        val client = createClient {
            install(ClientContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }

        val auth = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("fcm.user@example.com", "StrongPassword#2026", "FCM User", "UTC", "$"))
        }.body<AuthResponse>()

        val validToken = "fcm_token_device_1234567890_abcdef"
        val regResp = client.post("/devices/register") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                RegisterDeviceRequest(
                    fcmToken = validToken,
                    platform = "ANDROID",
                    appVersion = "1.0.0",
                    preferences = DeviceNotificationPreferencesDto(
                        notifyNewBills = true,
                        notifyDueReminders = true,
                        notifySyncUpdates = false,
                        notifyAuthAlerts = true
                    )
                )
            )
        }
        assertEquals(HttpStatusCode.OK, regResp.status)
        val device = regResp.body<DeviceRegistrationDto>()
        assertEquals("ANDROID", device.platform)
        assertFalse(device.preferences.notifySyncUpdates)

        val userId = UUID.fromString(auth.user.id)

        // SYNC_COMPLETED should be filtered out because notifySyncUpdates = false
        val syncSent = services.fcmPushService.notifyUser(
            userId = userId,
            eventType = PushEventType.SYNC_COMPLETED,
            itemsUpserted = 0,
            messagesScanned = 12
        )
        assertEquals(0, syncSent)
        assertEquals(0, capturedFcmBodies.size)

        // NEW_BILLS_DETECTED should be delivered with data-only payload and ZERO sensitive PII
        val billsSent = services.fcmPushService.notifyUser(
            userId = userId,
            eventType = PushEventType.NEW_BILLS_DETECTED,
            itemsUpserted = 2,
            messagesScanned = 15
        )
        assertEquals(1, billsSent)
        assertEquals(1, capturedFcmBodies.size)
        val fcmPayload = capturedFcmBodies.single()
        assertTrue(fcmPayload.contains("NEW_BILLS_DETECTED"))
        assertTrue(fcmPayload.contains("\"itemsUpserted\":\"2\""))
        assertFalse(fcmPayload.contains("fcm.user@example.com"))
        assertFalse(fcmPayload.contains("\"notification\""))

        // Update preferences to enable notifySyncUpdates
        val patchResp = client.patch("/devices/preferences") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                UpdateDevicePreferencesRequest(
                    fcmToken = validToken,
                    preferences = DeviceNotificationPreferencesDto(
                        notifyNewBills = true,
                        notifyDueReminders = true,
                        notifySyncUpdates = true,
                        notifyAuthAlerts = true
                    )
                )
            )
        }
        assertEquals(HttpStatusCode.OK, patchResp.status)
        assertEquals(1, patchResp.body<UpdatePreferencesResponse>().updatedDevices)

        // Simulate UNREGISTERED error -> backend automatically revokes token
        forceUnregisteredOnToken = validToken
        val sentAfterUnregistered = services.fcmPushService.notifyUser(
            userId = userId,
            eventType = PushEventType.SYNC_COMPLETED,
            itemsUpserted = 1
        )
        assertEquals(0, sentAfterUnregistered)

        val revokedAt = services.databaseFactory.dbQuery {
            DeviceRegistrationsTable.selectAll().single()[DeviceRegistrationsTable.revokedAt]
        }
        assertNotNull(revokedAt)

        // Re-register and explicitly delete via DELETE /devices/register
        val secondToken = "fcm_token_device_0987654321_fedcba"
        forceUnregisteredOnToken = null
        client.post("/devices/register") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(RegisterDeviceRequest(fcmToken = secondToken))
        }
        val deleteResp = client.delete("/devices/register?fcmToken=$secondToken") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, deleteResp.status)
        assertTrue(deleteResp.body<DeleteDeviceResponse>().revoked)
    }

    @Test
    fun `due-items delta query supports updatedAfter and includeDeleted tombstones`() = testApplication {
        val services = BackendServices.build(TestSupport.createTestConfig())
        application { configureDueWiseBackend(services) }

        val client = createClient {
            install(ClientContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }

        val auth = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("delta@example.com", "StrongPassword#2026", "Delta", "UTC", "$"))
        }.body<AuthResponse>()

        val userId = UUID.fromString(auth.user.id)
        val account = services.gmailAccountRepository.upsertConnectedAccount(
            userId = userId,
            gmailEmail = "delta@gmail.com",
            refreshToken = "delta-refresh-token",
            scope = "openid https://www.googleapis.com/auth/gmail.readonly",
            encryptor = services.envelopeEncryptor
        )
        val nowMs = System.currentTimeMillis()
        val parsed = com.duewise.engine.parser.OnDeviceTransactionParser.parse(
            rawText = "Your Netflix subscription will renew on 25 Dec 2026 for ₹649.00. Ref: NFLX-778899",
            sender = "Netflix",
            sourceType = com.duewise.engine.models.SourceType.GMAIL,
            referenceTimeMillis = nowMs
        )!!
        val upserted = services.dueItemRepository.upsertParsedCandidates(
            userId = userId,
            gmailAccountId = account.id,
            userZoneId = "UTC",
            inputs = listOf(
                com.duewise.backend.db.CandidateSyncInput(
                    gmailMessageId = "gmail-msg-delta-1",
                    historyId = 100L,
                    internalDateMs = nowMs,
                    candidate = parsed
                )
            )
        ).single()
        val createdItemId = requireNotNull(upserted.matchedDueItemId)

        val firstPage = client.get("/due-items") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }.body<DueItemsListResponse>()
        assertEquals(1, firstPage.count)
        assertTrue(firstPage.serverTime.isNotBlank())

        val checkpoint = Instant.now().plusMillis(5).toString()
        Thread.sleep(25)

        val delResp = client.delete("/due-items/$createdItemId") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, delResp.status)

        val delta = client.get("/due-items?updatedAfter=$checkpoint&includeDeleted=true") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }.body<DueItemsListResponse>()
        assertEquals(1, delta.count)
        assertNotNull(delta.items.single().deletedAt)
    }
}
