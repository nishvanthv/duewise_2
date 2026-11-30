package com.duewise.backend

import com.duewise.backend.db.GmailMessageRefsTable
import com.duewise.backend.db.OAuthCredentialsTable
import com.duewise.backend.gmail.GmailRateLimiter
import com.duewise.backend.gmail.GoogleOAuthClient
import com.duewise.backend.routes.AuthResponse
import com.duewise.backend.routes.DisconnectGmailAccountResponse
import com.duewise.backend.routes.GmailAccountsListResponse
import com.duewise.backend.routes.GmailCallbackSuccessResponse
import com.duewise.backend.routes.GmailConnectResponse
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
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GmailOAuthRoutesTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    @Test
    fun `oauth connect, callback PKCE exchange, encrypted refresh storage, multi-account management, and revocation`() = testApplication {
        val revokedTokens = mutableListOf<String>()
        var activeEmail = "personal.user@gmail.com"
        var activeRefreshToken = "refresh-token-personal-001"
        var grantedScope = "openid https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/gmail.readonly"

        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url.startsWith("https://oauth2.googleapis.com/token") -> {
                    respond(
                        content = """
                            {
                              "access_token": "ya29.mock-access-$activeEmail",
                              "expires_in": 3600,
                              "refresh_token": "$activeRefreshToken",
                              "scope": "$grantedScope",
                              "token_type": "Bearer"
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://openidconnect.googleapis.com/v1/userinfo") -> {
                    respond(
                        content = """
                            {
                              "sub": "google-sub-$activeEmail",
                              "email": "$activeEmail",
                              "email_verified": true
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://oauth2.googleapis.com/revoke") -> {
                    revokedTokens.add(request.body.toString())
                    respond(content = "{}", status = HttpStatusCode.OK, headers = jsonHeaders)
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/profile") -> {
                    respond(
                        content = """{"emailAddress":"$activeEmail","messagesTotal":1,"threadsTotal":1,"historyId":"9001"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/messages") -> {
                    respond(content = """{"messages":[]}""", status = HttpStatusCode.OK, headers = jsonHeaders)
                }
                else -> respond(content = """{"error":"unexpected"}""", status = HttpStatusCode.NotFound, headers = jsonHeaders)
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

        val testClient = createClient {
            followRedirects = false
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        // Register User A and User B
        val userAResp = testClient.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("alice@example.com", "StrongPass#2026", "Alice", "Asia/Kolkata", "₹"))
        }
        assertEquals(HttpStatusCode.Created, userAResp.status)
        val tokenA = userAResp.body<AuthResponse>().accessToken

        val userBResp = testClient.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("bob@example.com", "StrongPass#2026", "Bob", "UTC", "$"))
        }
        assertEquals(HttpStatusCode.Created, userBResp.status)
        val tokenB = userBResp.body<AuthResponse>().accessToken

        // Reject unsafe redirectAfter (open-redirect protection)
        val badRedirectResp = testClient.get("/gmail/connect?redirectAfter=https://evil.example.com/steal") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }
        assertEquals(HttpStatusCode.BadRequest, badRedirectResp.status)

        // 1. Connect Personal Gmail for Alice
        val connect1 = testClient.get("/gmail/connect?loginHint=personal.user@gmail.com") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }
        assertEquals(HttpStatusCode.OK, connect1.status)
        val connect1Body = connect1.body<GmailConnectResponse>()
        assertTrue(connect1Body.authorizationUrl.contains("access_type=offline"))
        assertTrue(connect1Body.authorizationUrl.contains("prompt=consent"))
        assertTrue(connect1Body.authorizationUrl.contains("code_challenge_method=S256"))
        val parsedAuthParams = io.ktor.http.Url(connect1Body.authorizationUrl).parameters
        assertTrue(parsedAuthParams["scope"].orEmpty().contains(GoogleOAuthClient.SCOPE_GMAIL_READONLY))

        // Callback returns 302 deep-link redirect without exposing tokens
        val callback1 = testClient.get("/gmail/callback?code=auth-code-1&state=${connect1Body.state}") {
            header(HttpHeaders.Accept, ContentType.Text.Html.toString())
        }
        assertEquals(HttpStatusCode.Found, callback1.status)
        val location = callback1.headers[HttpHeaders.Location]
        assertNotNull(location)
        assertTrue(location.startsWith("duewise://oauth/callback"))
        assertTrue(location.contains("status=connected"))
        assertFalse(location.contains("refresh-token"))
        assertFalse(location.contains("ya29."))

        // Wait for async initial sync launched by callback to complete cleanly
        services.syncCoordinatorService.awaitActiveSyncs()

        // Replay of the exact same state token MUST be rejected
        val replayResp = testClient.get("/gmail/callback?code=auth-code-1&state=${connect1Body.state}") {
            header(HttpHeaders.Accept, ContentType.Application.Json.toString())
        }
        assertEquals(HttpStatusCode.BadRequest, replayResp.status)

        // Verify refresh token is envelope-encrypted in DB (never plaintext)
        transaction(services.databaseFactory.database) {
            val credRows = OAuthCredentialsTable.selectAll().toList()
            assertEquals(1, credRows.size)
            val cipherTextStr = String(credRows.first()[OAuthCredentialsTable.encryptedRefreshToken], StandardCharsets.UTF_8)
            assertNotEquals("refresh-token-personal-001", cipherTextStr)
            assertFalse(cipherTextStr.contains("refresh-token"))
        }

        // 2. Connect a second Gmail account (Work) for Alice
        activeEmail = "work.user@gmail.com"
        activeRefreshToken = "refresh-token-work-002"
        val connect2 = testClient.get("/gmail/connect") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }
        val state2 = connect2.body<GmailConnectResponse>().state
        val callback2 = testClient.get("/gmail/callback?code=auth-code-2&state=$state2") {
            header(HttpHeaders.Accept, ContentType.Application.Json.toString())
        }
        assertEquals(HttpStatusCode.OK, callback2.status)
        val cb2Json = callback2.body<GmailCallbackSuccessResponse>()
        assertEquals("work.user@gmail.com", cb2Json.account.gmailEmail)
        services.syncCoordinatorService.awaitActiveSyncs()

        // Reject granular consent missing gmail.readonly scope
        activeEmail = "partial.user@gmail.com"
        grantedScope = "openid https://www.googleapis.com/auth/userinfo.email"
        val connect3 = testClient.get("/gmail/connect") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }
        val state3 = connect3.body<GmailConnectResponse>().state
        val callback3 = testClient.get("/gmail/callback?code=auth-code-3&state=$state3") {
            header(HttpHeaders.Accept, ContentType.Application.Json.toString())
        }
        assertEquals(HttpStatusCode.Forbidden, callback3.status)
        assertEquals(1, revokedTokens.size) // Revoked unwanted partial token

        // Alice sees both active accounts; Bob sees 0
        val aliceAccounts = testClient.get("/gmail/accounts") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<GmailAccountsListResponse>()
        assertEquals(2, aliceAccounts.accounts.size)

        val bobAccounts = testClient.get("/gmail/accounts") {
            header(HttpHeaders.Authorization, "Bearer $tokenB")
        }.body<GmailAccountsListResponse>()
        assertEquals(0, bobAccounts.accounts.size)

        val personalId = aliceAccounts.accounts.first { it.gmailEmail == "personal.user@gmail.com" }.id

        // Tenant isolation: Bob cannot patch or delete Alice's account
        val bobPatch = testClient.patch("/gmail/accounts/$personalId") {
            header(HttpHeaders.Authorization, "Bearer $tokenB")
            contentType(ContentType.Application.Json)
            setBody("""{"allInboxScanEnabled":false}""")
        }
        assertEquals(HttpStatusCode.NotFound, bobPatch.status)

        val bobDelete = testClient.delete("/gmail/accounts/$personalId") {
            header(HttpHeaders.Authorization, "Bearer $tokenB")
        }
        assertEquals(HttpStatusCode.NotFound, bobDelete.status)

        // Alice toggles allInboxScanEnabled
        val alicePatch = testClient.patch("/gmail/accounts/$personalId") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
            contentType(ContentType.Application.Json)
            setBody("""{"allInboxScanEnabled":false}""")
        }
        assertEquals(HttpStatusCode.OK, alicePatch.status)

        // Alice disconnects personal account -> revokes token at Google & deletes oauth_credentials
        val aliceDelete = testClient.delete("/gmail/accounts/$personalId") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }
        assertEquals(HttpStatusCode.OK, aliceDelete.status)
        val deleteResult = aliceDelete.body<DisconnectGmailAccountResponse>()
        assertEquals("DISCONNECTED", deleteResult.status)
        assertTrue(deleteResult.googleTokenRevoked)
        assertEquals(2, revokedTokens.size)

        val remainingAccounts = testClient.get("/gmail/accounts") {
            header(HttpHeaders.Authorization, "Bearer $tokenA")
        }.body<GmailAccountsListResponse>()
        assertEquals(1, remainingAccounts.accounts.size)
        assertEquals("work.user@gmail.com", remainingAccounts.accounts.first().gmailEmail)

        transaction(services.databaseFactory.database) {
            val personalUuid = UUID.fromString(personalId)
            val creds = OAuthCredentialsTable.selectAll()
                .where { OAuthCredentialsTable.gmailAccountId eq personalUuid }
                .count()
            val refs = GmailMessageRefsTable.selectAll()
                .where { GmailMessageRefsTable.gmailAccountId eq personalUuid }
                .count()
            assertEquals(0L, creds)
            assertEquals(0L, refs)
        }
    }
}
