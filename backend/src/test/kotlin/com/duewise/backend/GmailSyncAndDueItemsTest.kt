package com.duewise.backend

import com.duewise.backend.db.DueItemsTable
import com.duewise.backend.db.GmailAccountRepository
import com.duewise.backend.db.GmailMessageRefsTable
import com.duewise.backend.db.OAuthCredentialsTable
import com.duewise.backend.db.PaymentReferencesTable
import com.duewise.backend.gmail.GmailRateLimiter
import com.duewise.backend.routes.AuthResponse
import com.duewise.backend.routes.DueItemDto
import com.duewise.backend.routes.DueItemsListResponse
import com.duewise.backend.routes.GmailSyncStatusResponse
import com.duewise.backend.routes.GmailSyncTriggerResponse
import com.duewise.backend.routes.RegisterRequest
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
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GmailSyncAndDueItemsTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun encodeB64Url(text: String): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    }

    @Test
    fun `initial sync handles pagination, 429 rate-limit, 401 token refresh, deduplication, zero raw body retention, and idempotency`() = testApplication {
        val uniqueSentinelBody = "SECRET_FULL_RAW_EMAIL_BODY_SENTINEL_DO_NOT_PERSIST_991122"
        val paddingText = "Thank you for banking with us. Please review your statement terms and conditions carefully in your account portal. ".repeat(4)
        val hdfcHtml = """
            <html>
              <body>
                <h2>HDFC Credit Card Statement</h2>
                <table>
                  <tr><td>Total Amount Due</td><td>&#8377;18,450.50</td></tr>
                  <tr><td>Minimum Amount Due</td><td>&#8377;920.00</td></tr>
                  <tr><td>Due Date</td><td>05 Dec 2026</td></tr>
                </table>
                <p>Statement #STMT-99881</p>
                <p>$paddingText</p>
                <p>$uniqueSentinelBody</p>
                <p>$paddingText</p>
              </body>
            </html>
        """.trimIndent()
        val spotifyPlain = """
            Hello Alice,
            Your Spotify Duo plan will auto-renew on 15 Dec 2026 for ₹149.00 per month.
            Reference: MANDATE-55441.
            $paddingText
            $uniqueSentinelBody
        """.trimIndent()
        val promoPlain = "Special Offer! Get Netflix starting at ₹149/month. Subscribe now! $uniqueSentinelBody"
        // Duplicate reminder for the exact same HDFC statement (should club into 1 due item)
        val hdfcReminderPlain = """
            Reminder: Your HDFC Credit Card statement #STMT-99881 Total Amount Due is ₹18,450.50.
            Pay by 05 Dec 2026.
            $paddingText
            $uniqueSentinelBody
        """.trimIndent()

        var messageListCalls = 0
        var getMsg1RateLimitHits = 0
        var getMsg2UnauthorizedHits = 0
        var refreshCalls = 0
        var messageFetchCalls = 0

        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            val authHeader = request.headers[HttpHeaders.Authorization].orEmpty()

            when {
                url.startsWith("https://oauth2.googleapis.com/token") -> {
                    refreshCalls++
                    val tokenVal = if (refreshCalls == 1) "access-token-initial" else "access-token-refreshed"
                    respond(
                        content = """{"access_token":"$tokenVal","expires_in":3600,"token_type":"Bearer"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/profile") -> {
                    respond(
                        content = """{"emailAddress":"alice.bills@gmail.com","messagesTotal":4,"threadsTotal":4,"historyId":"45000"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/messages?") -> {
                    messageListCalls++
                    val pageToken = request.url.parameters["pageToken"]
                    val query = request.url.parameters["q"].orEmpty()
                    if (query == "newer_than:30d" && pageToken == null) {
                        respond(
                            content = """{"messages":[{"id":"msg-1"},{"id":"msg-2"}],"nextPageToken":"page-2-token"}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders
                        )
                    } else if (query == "newer_than:30d" && pageToken == "page-2-token") {
                        respond(
                            content = """{"messages":[{"id":"msg-3"}]}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders
                        )
                    } else {
                        respond(
                            content = """{"messages":[{"id":"msg-4"}]}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders
                        )
                    }
                }
                url.contains("/gmail/v1/users/me/messages/msg-1") -> {
                    if (getMsg1RateLimitHits == 0) {
                        getMsg1RateLimitHits++
                        respond(
                            content = """{"error":{"code":429,"message":"Too many requests"}}""",
                            status = HttpStatusCode.TooManyRequests,
                            headers = headersOf(
                                HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
                                HttpHeaders.RetryAfter to listOf("1")
                            )
                        )
                    } else {
                        messageFetchCalls++
                        respond(
                            content = """
                                {
                                  "id": "msg-1",
                                  "historyId": "45010",
                                  "internalDate": "1795500000000",
                                  "snippet": "HDFC Credit Card Total Amount Due ₹18,450.50",
                                  "payload": {
                                    "mimeType": "text/html",
                                    "headers": [
                                      {"name": "Subject", "value": "HDFC Credit Card Statement"},
                                      {"name": "From", "value": "HDFC Bank <alerts@hdfcbank.net>"}
                                    ],
                                    "body": {"data": "${encodeB64Url(hdfcHtml)}"}
                                  }
                                }
                            """.trimIndent(),
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders
                        )
                    }
                }
                url.contains("/gmail/v1/users/me/messages/msg-2") -> {
                    if (getMsg2UnauthorizedHits == 0 && authHeader == "Bearer access-token-initial") {
                        getMsg2UnauthorizedHits++
                        respond(
                            content = """{"error":{"code":401,"message":"Invalid Credentials"}}""",
                            status = HttpStatusCode.Unauthorized,
                            headers = jsonHeaders
                        )
                    } else {
                        messageFetchCalls++
                        respond(
                            content = """
                                {
                                  "id": "msg-2",
                                  "historyId": "45020",
                                  "internalDate": "1795510000000",
                                  "snippet": "Your Spotify Duo plan will auto-renew",
                                  "payload": {
                                    "mimeType": "text/plain",
                                    "headers": [
                                      {"name": "Subject", "value": "Spotify Renewal Notice"},
                                      {"name": "From", "value": "Spotify <no-reply@spotify.com>"}
                                    ],
                                    "body": {"data": "${encodeB64Url(spotifyPlain)}"}
                                  }
                                }
                            """.trimIndent(),
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders
                        )
                    }
                }
                url.contains("/gmail/v1/users/me/messages/msg-3") -> {
                    messageFetchCalls++
                    respond(
                        content = """
                            {
                              "id": "msg-3",
                              "historyId": "45025",
                              "internalDate": "1795520000000",
                              "snippet": "Special Offer Netflix",
                              "payload": {
                                "mimeType": "text/plain",
                                "headers": [
                                  {"name": "Subject", "value": "Special Offer"},
                                  {"name": "From", "value": "promo@spam.example.com"}
                                ],
                                "body": {"data": "${encodeB64Url(promoPlain)}"}
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.contains("/gmail/v1/users/me/messages/msg-4") -> {
                    messageFetchCalls++
                    respond(
                        content = """
                            {
                              "id": "msg-4",
                              "historyId": "45040",
                              "internalDate": "1795530000000",
                              "snippet": "Reminder HDFC Credit Card Total Amount Due ₹18,450.50",
                              "payload": {
                                "mimeType": "text/plain",
                                "headers": [
                                  {"name": "Subject", "value": "Payment Reminder"},
                                  {"name": "From", "value": "alerts@hdfcbank.net"}
                                ],
                                "body": {"data": "${encodeB64Url(hdfcReminderPlain)}"}
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                else -> respond(content = """{"error":"not_found"}""", status = HttpStatusCode.NotFound, headers = jsonHeaders)
            }
        }

        val mockHttp = HttpClient(mockEngine) {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val config = TestSupport.createTestConfig()
        val services = BackendServices.build(
            config = config,
            httpClientOverride = mockHttp,
            rateLimiterOverride = GmailRateLimiter(minIntervalMs = 0L, delayFn = {})
        )

        application {
            configureDueWiseBackend(services)
        }

        val client = createClient {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        // Register Alice & Bob
        val aliceAuth = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("alice.sync@example.com", "StrongPass#2026", "Alice", "Asia/Kolkata", "₹"))
        }.body<AuthResponse>()

        val bobAuth = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("bob.sync@example.com", "StrongPass#2026", "Bob", "UTC", "$"))
        }.body<AuthResponse>()

        // Connect Alice's Gmail account directly via repository (using real EnvelopeEncryptor)
        val aliceAccount = services.gmailAccountRepository.upsertConnectedAccount(
            userId = UUID.fromString(aliceAuth.user.id),
            gmailEmail = "alice.bills@gmail.com",
            refreshToken = "encrypted-refresh-token-xyz",
            scope = "openid https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/gmail.readonly",
            encryptor = services.envelopeEncryptor
        )

        // Trigger initial sync with ?wait=true
        val syncResp = client.post("/gmail/sync?wait=true") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"accountId":"${aliceAccount.id}"}""")
        }
        assertEquals(HttpStatusCode.OK, syncResp.status)
        val syncBody = syncResp.body<GmailSyncTriggerResponse>()
        assertEquals("SYNC", syncBody.mode)
        assertEquals(1, syncBody.results.size)

        val result = syncBody.results.first()
        assertEquals("SUCCEEDED", result.status)
        assertEquals(4, result.messagesListed)
        assertEquals(4, result.newMessagesInspected)
        assertEquals(3, result.itemsUpserted) // msg-1, msg-2, msg-4 matched; msg-3 promo rejected
        assertEquals(45040L, result.lastHistoryId)
        assertEquals(1, getMsg1RateLimitHits)
        assertEquals(1, getMsg2UnauthorizedHits)
        assertEquals(2, refreshCalls) // initial + 401 refresh
        assertEquals(3, messageListCalls) // 2 pages for query 1 + 1 page for query 2
        assertEquals(4, messageFetchCalls)

        // Verify GET /due-items returns 2 deduplicated items (HDFC Credit Card merged=2 + Spotify Duo)
        val itemsResp = client.get("/due-items") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }.body<DueItemsListResponse>()
        assertEquals(2, itemsResp.count)

        val hdfc = itemsResp.items.firstOrNull { it.title == "HDFC Credit Card" }
        val spotify = itemsResp.items.firstOrNull { it.title == "Spotify Duo" }
        assertNotNull(hdfc)
        assertNotNull(spotify)
        assertEquals(18450.50, hdfc.amount, 0.01)
        assertEquals(2, hdfc.mergedCount)
        assertTrue(hdfc.referenceKeys.contains("TX:STMT99881"))
        assertEquals(149.0, spotify.amount, 0.01)
        assertTrue(spotify.referenceKeys.contains("TX:MANDATE55441"))

        // Verify ZERO raw email body sentinel stored in due_items and note is bounded snippet <= 280 chars
        transaction(services.databaseFactory.database) {
            val allNotes = DueItemsTable.selectAll().map { it[DueItemsTable.note] }
            assertTrue(allNotes.all { it.length <= 280 }, "Note exceeded 280 chars: $allNotes")
            assertFalse(allNotes.any { it.contains(uniqueSentinelBody) }, "Sentinel found in notes: $allNotes")
            assertEquals(4L, GmailMessageRefsTable.selectAll().count())
            assertTrue(PaymentReferencesTable.selectAll().count() >= 2L)
        }

        // Verify idempotency: second sync skips all 4 known gmail_message_refs (0 extra getMessage calls)
        val secondSync = client.post("/gmail/sync?wait=true") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }.body<GmailSyncTriggerResponse>().results.first()
        assertEquals(0, secondSync.newMessagesInspected)
        assertEquals(0, secondSync.itemsUpserted)
        assertEquals(4, messageFetchCalls) // unchanged!

        // Check /gmail/sync/status
        val statusResp = client.get("/gmail/sync/status") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }.body<GmailSyncStatusResponse>()
        assertEquals(1, statusResp.accounts.size)
        assertEquals(45040L, statusResp.accounts.first().lastHistoryId)
        assertTrue(statusResp.recentJobs.size >= 2)

        // Tenant isolation + DueItems CRUD: Bob gets 0 items and 404 on Alice's item
        val bobItems = client.get("/due-items") {
            header(HttpHeaders.Authorization, "Bearer ${bobAuth.accessToken}")
        }.body<DueItemsListResponse>()
        assertEquals(0, bobItems.count)

        val bobGetAliceItem = client.get("/due-items/${hdfc.id}") {
            header(HttpHeaders.Authorization, "Bearer ${bobAuth.accessToken}")
        }
        assertEquals(HttpStatusCode.NotFound, bobGetAliceItem.status)

        // Alice marks HDFC paid via PATCH and filters by ?isPaid=true
        val patched = client.patch("/due-items/${hdfc.id}") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"isPaidOrCompleted":true}""")
        }
        assertEquals(HttpStatusCode.OK, patched.status)
        assertTrue(patched.body<DueItemDto>().isPaidOrCompleted)

        val paidOnly = client.get("/due-items?isPaid=true") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }.body<DueItemsListResponse>()
        assertEquals(1, paidOnly.count)
        assertEquals(hdfc.id, paidOnly.items.first().id)

        // Alice soft-deletes Spotify item
        val deleted = client.delete("/due-items/${spotify.id}") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, deleted.status)

        val afterDelete = client.get("/due-items") {
            header(HttpHeaders.Authorization, "Bearer ${aliceAuth.accessToken}")
        }.body<DueItemsListResponse>()
        assertEquals(1, afterDelete.count)
    }

    @Test
    fun `invalid_grant during refresh marks credential REVOKED and account REAUTH_REQUIRED`() = testApplication {
        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            if (url.startsWith("https://oauth2.googleapis.com/token")) {
                respond(
                    content = """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}""",
                    status = HttpStatusCode.BadRequest,
                    headers = jsonHeaders
                )
            } else {
                respond(content = """{"error":"unexpected"}""", status = HttpStatusCode.NotFound, headers = jsonHeaders)
            }
        }
        val mockHttp = HttpClient(mockEngine) {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val config = TestSupport.createTestConfig()
        val services = BackendServices.build(
            config = config,
            httpClientOverride = mockHttp,
            rateLimiterOverride = GmailRateLimiter(minIntervalMs = 0L, delayFn = {})
        )

        application {
            configureDueWiseBackend(services)
        }

        val client = createClient {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val auth = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("revoked@example.com", "StrongPass#2026", "RevokedUser", "UTC", "$"))
        }.body<AuthResponse>()

        val account = services.gmailAccountRepository.upsertConnectedAccount(
            userId = UUID.fromString(auth.user.id),
            gmailEmail = "revoked.user@gmail.com",
            refreshToken = "revoked-refresh-token",
            scope = "openid https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/gmail.readonly",
            encryptor = services.envelopeEncryptor
        )

        val syncResp = client.post("/gmail/sync?wait=true") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }.body<GmailSyncTriggerResponse>()

        assertEquals(1, syncResp.results.size)
        assertEquals("FAILED", syncResp.results.first().status)
        assertEquals("invalid_grant", syncResp.results.first().errorCode)

        val accountStatus = services.gmailAccountRepository.findActiveForUser(
            userId = UUID.fromString(auth.user.id),
            accountId = account.id
        )
        assertNotNull(accountStatus)
        assertEquals("REAUTH_REQUIRED", accountStatus.status)
        assertEquals("REVOKED", accountStatus.tokenStatus)

        transaction(services.databaseFactory.database) {
            val credStatus = OAuthCredentialsTable.selectAll()
                .where { OAuthCredentialsTable.gmailAccountId eq account.id }
                .single()[OAuthCredentialsTable.tokenStatus]
            assertEquals("REVOKED", credStatus)
        }
    }
}
