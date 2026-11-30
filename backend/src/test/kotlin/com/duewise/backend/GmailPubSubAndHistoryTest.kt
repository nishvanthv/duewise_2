package com.duewise.backend

import com.duewise.backend.config.GmailWatchConfig
import com.duewise.backend.config.InternalAuthConfig
import com.duewise.backend.db.AuditLogsTable
import com.duewise.backend.db.GmailSyncStateTable
import com.duewise.backend.db.NotificationEventsTable
import com.duewise.backend.db.SyncJobsTable
import com.duewise.backend.gmail.GmailRateLimiter
import com.duewise.backend.routes.AuthResponse
import com.duewise.backend.routes.DueItemsListResponse
import com.duewise.backend.routes.GmailSyncTriggerResponse
import com.duewise.backend.routes.MonitoringMetricsResponse
import com.duewise.backend.routes.RegisterRequest
import com.duewise.backend.routes.RetrySweepResponse
import com.duewise.backend.routes.WatchRenewalBatchResponse
import com.duewise.backend.routes.WebhookResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GmailPubSubAndHistoryTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun encodeB64(text: String): String {
        return Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun encodeB64Url(text: String): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun buildPubSubEnvelope(
        messageId: String,
        emailAddress: String,
        historyId: Long,
        extraSpoofPayload: String = ""
    ): String {
        val dataJson = """{"emailAddress":"$emailAddress","historyId":$historyId,"extraNote":"$extraSpoofPayload"}"""
        val encoded = encodeB64(dataJson)
        return """
            {
              "message": {
                "data": "$encoded",
                "messageId": "$messageId",
                "publishTime": "2026-11-29T07:50:00Z",
                "attributes": {
                  "spoofBill": "Pay Netflix ₹999.00 due tomorrow"
                }
              },
              "subscription": "projects/duewise-test/subscriptions/duewise-gmail-push"
            }
        """.trimIndent()
    }

    @Test
    fun `pubsub webhook auth, gmail watch registration and renewal, history sync, duplicate protection, expired history recovery, retry handling, and monitoring`() = testApplication {
        val rsaKeyPair = OidcTestKeySupport.generateRsaKeyPair()
        val jwksJson = OidcTestKeySupport.buildJwksJson("pubsub-kid-1" to (rsaKeyPair.public as RSAPublicKey))
        val pubsubSa = "duewise-pubsub-invoker@duewise-test.iam.gserviceaccount.com"
        val schedulerSa = "duewise-scheduler-invoker@duewise-test.iam.gserviceaccount.com"

        val validPubsubJwt = OidcTestKeySupport.signOidcJwt(
            keyPair = rsaKeyPair,
            kid = "pubsub-kid-1",
            audience = "https://api.test.duewise.app/internal/gmail/webhook",
            email = pubsubSa
        )
        val validSchedulerJwt = OidcTestKeySupport.signOidcJwt(
            keyPair = rsaKeyPair,
            kid = "pubsub-kid-1",
            audience = "https://api.test.duewise.app",
            email = schedulerSa
        )

        var watchCallCount = 0
        var stopCallCount = 0
        var historyCallCount = 0
        var forceHistory404 = false
        var forceHistory503 = false
        var returnRecoveryMessages = false
        var msg5FetchCount = 0
        var msg6FetchCount = 0
        var nextWatchExpirationMs = Instant.now().plusSeconds(604_800L).toEpochMilli()

        val airtelBody = """
            Your Airtel Postpaid bill #AIR-77112 for ₹1,199.00 is ready.
            Total Amount Due: ₹1,199.00. Due Date: 12 Dec 2026.
        """.trimIndent()
        val iciciRecoveredBody = """
            ICICI Bank Credit Card statement #ICICI-33445 Total Amount Due ₹6,540.00.
            Due Date: 18 Dec 2026.
        """.trimIndent()

        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url == "https://www.googleapis.com/oauth2/v3/certs" -> {
                    respond(content = jwksJson, status = HttpStatusCode.OK, headers = jsonHeaders)
                }
                url.startsWith("https://oauth2.googleapis.com/token") -> {
                    respond(
                        content = """{"access_token":"ya29.phase5-access","expires_in":3600,"token_type":"Bearer"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://oauth2.googleapis.com/revoke") -> {
                    respond(content = "{}", status = HttpStatusCode.OK, headers = jsonHeaders)
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/profile") -> {
                    respond(
                        content = """{"emailAddress":"alice.push@gmail.com","messagesTotal":2,"threadsTotal":2,"historyId":"50000"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/watch") -> {
                    watchCallCount++
                    respond(
                        content = """{"historyId":"50010","expiration":"$nextWatchExpirationMs"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/stop") -> {
                    stopCallCount++
                    respond(content = "", status = HttpStatusCode.NoContent)
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/messages?") -> {
                    val q = request.url.parameters["q"].orEmpty()
                    if (returnRecoveryMessages && q == "newer_than:30d") {
                        respond(
                            content = """{"messages":[{"id":"msg-6"}]}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders
                        )
                    } else {
                        respond(content = """{"messages":[]}""", status = HttpStatusCode.OK, headers = jsonHeaders)
                    }
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/history") -> {
                    historyCallCount++
                    if (forceHistory404) {
                        respond(
                            content = """{"error":{"code":404,"message":"Start history id is too old"}}""",
                            status = HttpStatusCode.NotFound,
                            headers = jsonHeaders
                        )
                    } else if (forceHistory503) {
                        respond(
                            content = """{"error":{"code":503,"message":"Gmail backend temporarily unavailable"}}""",
                            status = HttpStatusCode.ServiceUnavailable,
                            headers = jsonHeaders
                        )
                    } else {
                        val pageToken = request.url.parameters["pageToken"]
                        if (pageToken == null) {
                            respond(
                                content = """
                                    {
                                      "history": [
                                        {
                                          "id": "50120",
                                          "messagesAdded": [
                                            {"message": {"id": "msg-5", "labelIds": ["INBOX", "UNREAD"]}},
                                            {"message": {"id": "msg-spam", "labelIds": ["SPAM"]}}
                                          ]
                                        }
                                      ],
                                      "nextPageToken": "hist-page-2",
                                      "historyId": "50125"
                                    }
                                """.trimIndent(),
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders
                            )
                        } else {
                            respond(
                                content = """{"history":[{"id":"50130","messagesAdded":[]}],"historyId":"50150"}""",
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders
                            )
                        }
                    }
                }
                url.contains("/gmail/v1/users/me/messages/msg-5") -> {
                    msg5FetchCount++
                    respond(
                        content = """
                            {
                              "id": "msg-5",
                              "historyId": "50120",
                              "internalDate": "1795600000000",
                              "snippet": "Your Airtel Postpaid bill is ready",
                              "payload": {
                                "mimeType": "text/plain",
                                "headers": [
                                  {"name": "Subject", "value": "Airtel Postpaid Bill"},
                                  {"name": "From", "value": "Airtel <ebill@airtel.in>"}
                                ],
                                "body": {"data": "${encodeB64Url(airtelBody)}"}
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.contains("/gmail/v1/users/me/messages/msg-6") -> {
                    msg6FetchCount++
                    respond(
                        content = """
                            {
                              "id": "msg-6",
                              "historyId": "50500",
                              "internalDate": "1795650000000",
                              "snippet": "ICICI Bank Credit Card statement",
                              "payload": {
                                "mimeType": "text/plain",
                                "headers": [
                                  {"name": "Subject", "value": "ICICI Bank Statement"},
                                  {"name": "From", "value": "ICICI Bank <alerts@icicibank.com>"}
                                ],
                                "body": {"data": "${encodeB64Url(iciciRecoveredBody)}"}
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                else -> respond(content = """{"messages":[]}""", status = HttpStatusCode.OK, headers = jsonHeaders)
            }
        }

        val mockHttp = HttpClient(mockEngine) {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val config = TestSupport.createTestConfig(
            gmailWatch = GmailWatchConfig(
                pubsubTopicName = "projects/duewise-test/topics/duewise-gmail-events",
                renewBeforeHours = 48L,
                autoRegisterOnSync = true
            ),
            internalAuth = InternalAuthConfig(
                expectedAudience = "https://api.test.duewise.app",
                allowedServiceAccounts = setOf(pubsubSa, schedulerSa),
                oidcJwksUrl = "https://www.googleapis.com/oauth2/v3/certs",
                allowLocalUnverifiedInternalCalls = false
            )
        )

        val services = BackendServices.build(
            config = config,
            httpClientOverride = mockHttp,
            rateLimiterOverride = GmailRateLimiter(minIntervalMs = 0L, maxRetries = 0, delayFn = {})
        )

        application {
            configureDueWiseBackend(services)
        }

        val client = createClient {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        // 1. Unauthenticated call to internal endpoints MUST be rejected (401)
        val unauthWebhook = client.post("/internal/gmail/webhook") {
            contentType(ContentType.Application.Json)
            setBody(buildPubSubEnvelope("ps-unauth", "alice.push@gmail.com", 50150L))
        }
        assertEquals(HttpStatusCode.Unauthorized, unauthWebhook.status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/internal/gmail/renew-watch").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/internal/monitoring/metrics").status)

        // Register Alice & connect Gmail account
        val aliceAuth = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("alice.push@example.com", "StrongPass#2026", "Alice", "Asia/Kolkata", "₹"))
        }.body<AuthResponse>()

        val account = services.gmailAccountRepository.upsertConnectedAccount(
            userId = UUID.fromString(aliceAuth.user.id),
            gmailEmail = "alice.push@gmail.com",
            refreshToken = "refresh-token-phase5",
            scope = "openid https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/gmail.readonly",
            encryptor = services.envelopeEncryptor
        )

        // 2. Initial sync automatically registers Gmail users.watch and persists watch_expiration_at
        val initialSync = client.post("/gmail/sync?wait=true") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }.body<GmailSyncTriggerResponse>()
        assertEquals("SUCCEEDED", initialSync.results.first().status)
        assertEquals(1, watchCallCount)
        assertEquals(50010L, initialSync.results.first().lastHistoryId)

        val afterInitAccount = services.gmailAccountRepository.findActiveForUser(
            UUID.fromString(aliceAuth.user.id),
            account.id
        )
        assertNotNull(afterInitAccount?.watchExpirationAt)

        // 3. Authenticated Pub/Sub push notification triggers History API sync & message retrieval
        // Include fake "Netflix ₹999" in Pub/Sub attributes/extra fields to prove Pub/Sub payloads are NOT parsed!
        val webhook1 = client.post("/internal/gmail/webhook") {
            header(HttpHeaders.Authorization, "Bearer $validPubsubJwt")
            contentType(ContentType.Application.Json)
            setBody(
                buildPubSubEnvelope(
                    messageId = "pubsub-msg-001",
                    emailAddress = "alice.push@gmail.com",
                    historyId = 50150L,
                    extraSpoofPayload = "Spotify ₹499 due tomorrow"
                )
            )
        }
        assertEquals(HttpStatusCode.OK, webhook1.status)
        val webhook1Body = webhook1.body<WebhookResponse>()
        assertEquals("processed", webhook1Body.status)
        assertEquals(1, webhook1Body.accountsProcessed)
        assertEquals(1, webhook1Body.messagesScanned) // msg-5 fetched; msg-spam filtered out
        assertEquals(1, webhook1Body.itemsUpserted)
        assertEquals(2, historyCallCount) // 2 pages via nextPageToken
        assertEquals(1, msg5FetchCount)

        // Verify ONLY Airtel from Gmail API exists (NOT spoofed Netflix/Spotify from Pub/Sub payload!)
        val itemsAfterPush = client.get("/due-items") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }.body<DueItemsListResponse>()
        assertEquals(1, itemsAfterPush.count)
        assertTrue(itemsAfterPush.items.first().title.contains("Airtel", ignoreCase = true))
        assertEquals(1199.0, itemsAfterPush.items.first().amount, 0.01)
        assertFalse(itemsAfterPush.items.any { it.title.contains("Netflix", ignoreCase = true) || it.title.contains("Spotify", ignoreCase = true) })

        // 4. Duplicate Pub/Sub messageId is ignored without touching Gmail API
        val dupWebhook = client.post("/internal/gmail/webhook") {
            header(HttpHeaders.Authorization, "Bearer $validPubsubJwt")
            contentType(ContentType.Application.Json)
            setBody(buildPubSubEnvelope("pubsub-msg-001", "alice.push@gmail.com", 50150L))
        }
        assertEquals(HttpStatusCode.OK, dupWebhook.status)
        assertEquals("duplicate_ignored", dupWebhook.body<WebhookResponse>().status)
        assertEquals(2, historyCallCount) // unchanged!

        // 5. Stale historyId (<= lastHistoryId=50150) is ignored without calling History API
        val staleWebhook = client.post("/internal/gmail/webhook") {
            header(HttpHeaders.Authorization, "Bearer $validPubsubJwt")
            contentType(ContentType.Application.Json)
            setBody(buildPubSubEnvelope("pubsub-msg-002-stale", "alice.push@gmail.com", 50100L))
        }
        assertEquals(HttpStatusCode.OK, staleWebhook.status)
        assertEquals("stale_ignored", staleWebhook.body<WebhookResponse>().status)
        assertEquals(2, historyCallCount) // unchanged!

        // 6. Retry handling: transient 503 on History API returns 503 NACK & schedules PENDING retry job
        forceHistory503 = true
        val transientWebhook = client.post("/internal/gmail/webhook") {
            header(HttpHeaders.Authorization, "Bearer $validPubsubJwt")
            contentType(ContentType.Application.Json)
            setBody(buildPubSubEnvelope("pubsub-msg-003-transient", "alice.push@gmail.com", 50200L))
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, transientWebhook.status)
        assertEquals("retry_scheduled", transientWebhook.body<WebhookResponse>().status)

        // Verify sync_jobs has a PENDING retry job and notification_events is FAILED_RETRYABLE
        transaction(services.databaseFactory.database) {
            val pendingJobs = SyncJobsTable.selectAll()
                .where { SyncJobsTable.status eq "PENDING" }
                .toList()
            assertEquals(1, pendingJobs.size)
            assertEquals("HISTORY", pendingJobs.first()[SyncJobsTable.jobType])
            // Fast-forward next_run_at so retry sweep picks it up immediately
            SyncJobsTable.update({ SyncJobsTable.id eq pendingJobs.first()[SyncJobsTable.id] }) {
                it[nextRunAt] = Instant.now().minusSeconds(5)
            }

            val notifStatus = NotificationEventsTable.selectAll()
                .where { NotificationEventsTable.pubsubMessageId eq "pubsub-msg-003-transient" }
                .single()[NotificationEventsTable.status]
            assertEquals("FAILED_RETRYABLE", notifStatus)
        }

        // Recover via /internal/gmail/process worker
        forceHistory503 = false
        val retrySweep = client.post("/internal/gmail/process") {
            header(HttpHeaders.Authorization, "Bearer $validSchedulerJwt")
            contentType(ContentType.Application.Json)
            setBody("""{"limit":10}""")
        }
        assertEquals(HttpStatusCode.OK, retrySweep.status)
        val sweepBody = retrySweep.body<RetrySweepResponse>()
        assertEquals(1, sweepBody.checked)
        assertEquals(1, sweepBody.succeeded)

        // 7. Expired historyId recovery: 404 on users.history.list triggers full sync fallback & audit log
        forceHistory404 = true
        returnRecoveryMessages = true
        val expiredWebhook = client.post("/internal/gmail/webhook") {
            header(HttpHeaders.Authorization, "Bearer $validPubsubJwt")
            contentType(ContentType.Application.Json)
            setBody(buildPubSubEnvelope("pubsub-msg-004-expired", "alice.push@gmail.com", 50500L))
        }
        assertEquals(HttpStatusCode.OK, expiredWebhook.status)
        val expiredBody = expiredWebhook.body<WebhookResponse>()
        assertEquals("processed", expiredBody.status)
        assertEquals(1, expiredBody.expiredHistoryRecoveries)
        assertEquals(1, msg6FetchCount)
        forceHistory404 = false
        returnRecoveryMessages = false

        val itemsAfterRecovery = client.get("/due-items") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }.body<DueItemsListResponse>()
        assertEquals(2, itemsAfterRecovery.count)
        assertTrue(itemsAfterRecovery.items.any { it.title.contains("ICICI", ignoreCase = true) })

        transaction(services.databaseFactory.database) {
            val recoveryAudits = AuditLogsTable.selectAll()
                .where { AuditLogsTable.action eq "GMAIL_HISTORY_EXPIRED_RECOVERY" }
                .count()
            assertEquals(1L, recoveryAudits)
        }

        // 8. Watch renewal skips fresh watch, then renews when within 48h threshold
        val skipRenewal = client.post("/internal/gmail/renew-watch") {
            header(HttpHeaders.Authorization, "Bearer $validSchedulerJwt")
        }.body<WatchRenewalBatchResponse>()
        assertEquals(0, skipRenewal.checked) // watch is 7 days out

        // Move watch_expiration_at to +12 hours (< 48h threshold)
        transaction(services.databaseFactory.database) {
            GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq account.id }) {
                it[watchExpirationAt] = Instant.now().plusSeconds(12 * 3600L)
            }
        }
        nextWatchExpirationMs = Instant.now().plusSeconds(604_800L).toEpochMilli()
        val renewedBatch = client.post("/internal/gmail/renew-watch") {
            header(HttpHeaders.Authorization, "Bearer $validSchedulerJwt")
        }.body<WatchRenewalBatchResponse>()
        assertEquals(1, renewedBatch.checked)
        assertEquals(1, renewedBatch.renewed)
        assertEquals("RENEWED", renewedBatch.results.first().status)

        // 9. Monitoring metrics endpoint (JSON & Prometheus)
        val metricsJson = client.get("/internal/monitoring/metrics") {
            header(HttpHeaders.Authorization, "Bearer $validSchedulerJwt")
        }.body<MonitoringMetricsResponse>()
        assertTrue(metricsJson.runtime.webhooksReceived >= 4L)
        assertTrue(metricsJson.runtime.webhooksDuplicateIgnored >= 1L)
        assertTrue(metricsJson.runtime.webhooksStaleIgnored >= 1L)
        assertTrue(metricsJson.runtime.webhooksUnauthorized >= 3L)
        assertTrue(metricsJson.runtime.historyExpiredRecoveries >= 1L)
        assertTrue(metricsJson.runtime.watchesRenewed >= 1L)
        assertEquals(1L, metricsJson.fleet.activeGmailAccounts)

        val promText = client.get("/internal/monitoring/metrics?format=prometheus") {
            header(HttpHeaders.Authorization, "Bearer $validSchedulerJwt")
        }.bodyAsText()
        assertTrue(promText.contains("duewise_webhooks_received_total"))
        assertTrue(promText.contains("duewise_history_expired_recoveries_total 1"))

        // 10. Disconnecting account invokes Gmail users.stop before revoking OAuth token
        val deleteResp = client.delete("/gmail/accounts/${account.id}") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, deleteResp.status)
        assertEquals(1, stopCallCount)
    }
}
