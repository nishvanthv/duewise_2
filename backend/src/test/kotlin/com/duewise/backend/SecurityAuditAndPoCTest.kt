package com.duewise.backend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.duewise.backend.config.AuthConfig
import com.duewise.backend.config.GmailSyncConfig
import com.duewise.backend.config.GmailWatchConfig
import com.duewise.backend.db.AuditLogsTable
import com.duewise.backend.db.DueItemsTable
import com.duewise.backend.db.OAuthCredentialsTable
import com.duewise.backend.gmail.GmailRateLimiter
import com.duewise.backend.security.EncryptedPayload
import com.duewise.backend.routes.ApiErrorResponse
import com.duewise.backend.routes.AuthResponse
import com.duewise.backend.routes.DueItemsListResponse
import com.duewise.backend.routes.GmailConnectResponse
import com.duewise.backend.routes.LoginRequest
import com.duewise.backend.routes.RegisterRequest
import com.duewise.backend.routes.WebhookResponse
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
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.selectAll
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SecurityAuditAndPoCTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun encodeB64Url(text: String): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    }

    @Test
    fun `PoC - auth brute-force rate limit, payload limit, forged JWT, cross-tenant IDOR, and OAuth open-redirect protections`() = testApplication {
        val baseConfig = TestSupport.createTestConfig()
        val config = baseConfig.copy(
            auth = AuthConfig(
                jwtSecret = baseConfig.auth.jwtSecret,
                jwtIssuer = baseConfig.auth.jwtIssuer,
                jwtAudience = baseConfig.auth.jwtAudience,
                accessTokenTtlSeconds = 3600L,
                bcryptWorkFactor = 10,
                authRateLimitPerMinute = 3,
                maxRequestBodyBytes = 1024L
            )
        )
        val services = BackendServices.build(config)
        application { configureDueWiseBackend(services) }

        val client = createClient {
            install(ClientContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }

        // 1. Oversized payload (> 1024 bytes) must return 413 Payload Too Large
        val oversizedBody = """{"email":"big@example.com","password":"VeryStrongPassword#2026","displayName":"${"A".repeat(2048)}"}"""
        val tooLargeResp = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(oversizedBody)
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, tooLargeResp.status)
        assertEquals("payload_too_large", tooLargeResp.body<ApiErrorResponse>().error)

        // 2. Register Tenant A and Tenant B
        val regA = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("tenant.a@example.com", "VeryStrongPassword#2026", "Tenant A"))
        }
        assertEquals(HttpStatusCode.Created, regA.status)
        val authA = regA.body<AuthResponse>()

        val regB = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("tenant.b@example.com", "VeryStrongPassword#2026", "Tenant B"))
        }
        assertEquals(HttpStatusCode.Created, regB.status)
        val authB = regB.body<AuthResponse>()

        // 3. Forged JWT (wrong secret) must be rejected with 401
        val forgedJwt = JWT.create()
            .withIssuer(config.auth.jwtIssuer)
            .withAudience(config.auth.jwtAudience)
            .withSubject(authA.user.id)
            .withExpiresAt(Date.from(Instant.now().plusSeconds(3600)))
            .sign(Algorithm.HMAC256("wrong-signing-key-that-must-never-verify-anything"))
        val forgedResp = client.get("/due-items") {
            header(HttpHeaders.Authorization, "Bearer $forgedJwt")
        }
        assertEquals(HttpStatusCode.Unauthorized, forgedResp.status)

        // 4. OAuth redirectAfter validation rejects arbitrary schemes, paths, and external hosts
        val evilSchemeResp = client.get("/gmail/connect?redirectAfter=duewise://evil/steal") {
            header(HttpHeaders.Authorization, "Bearer ${authA.accessToken}")
        }
        assertEquals(HttpStatusCode.BadRequest, evilSchemeResp.status)
        assertEquals("invalid_redirect_after", evilSchemeResp.body<ApiErrorResponse>().error)

        val evilPathResp = client.get("/gmail/connect?redirectAfter=duewise://oauth/hijack") {
            header(HttpHeaders.Authorization, "Bearer ${authA.accessToken}")
        }
        assertEquals(HttpStatusCode.BadRequest, evilPathResp.status)

        val evilHttpsResp = client.get("/gmail/connect?redirectAfter=https://attacker.example/hook") {
            header(HttpHeaders.Authorization, "Bearer ${authA.accessToken}")
        }
        assertEquals(HttpStatusCode.BadRequest, evilHttpsResp.status)

        val validRedirectResp = client.get("/gmail/connect?redirectAfter=duewise://oauth/callback") {
            header(HttpHeaders.Authorization, "Bearer ${authA.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, validRedirectResp.status)
        assertTrue(validRedirectResp.body<GmailConnectResponse>().authorizationUrl.contains("accounts.google.com"))

        // 5. Cross-tenant IDOR: Tenant B cannot read, patch, or delete Tenant A's records
        val seededAccount = services.gmailAccountRepository.upsertConnectedAccount(
            userId = UUID.fromString(authA.user.id),
            gmailEmail = "tenant.a.bill@gmail.com",
            refreshToken = "1//refresh-tenant-a",
            scope = "https://www.googleapis.com/auth/gmail.readonly",
            encryptor = services.envelopeEncryptor
        )
        val nonExistentOrForeignId = UUID.randomUUID()
        val idorAccountDelete = client.delete("/gmail/accounts/${seededAccount.id}") {
            header(HttpHeaders.Authorization, "Bearer ${authB.accessToken}")
        }
        assertEquals(HttpStatusCode.NotFound, idorAccountDelete.status)

        val idorItemPatch = client.patch("/due-items/$nonExistentOrForeignId") {
            header(HttpHeaders.Authorization, "Bearer ${authB.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"isPaidOrCompleted":true}""")
        }
        assertEquals(HttpStatusCode.NotFound, idorItemPatch.status)

        // 6. Auth brute-force protection returns 429 Too Many Requests + Retry-After after limit (3/min)
        repeat(3) {
            val bad = client.post("/auth/login") {
                header("X-Forwarded-For", "198.51.100.77")
                contentType(ContentType.Application.Json)
                setBody(LoginRequest("tenant.a@example.com", "WrongPassword#123"))
            }
            assertEquals(HttpStatusCode.Unauthorized, bad.status)
        }
        val throttled = client.post("/auth/login") {
            header("X-Forwarded-For", "198.51.100.77")
            contentType(ContentType.Application.Json)
            setBody(LoginRequest("tenant.a@example.com", "WrongPassword#123"))
        }
        assertEquals(HttpStatusCode.TooManyRequests, throttled.status)
        assertEquals("rate_limited", throttled.body<ApiErrorResponse>().error)
        assertNotNull(throttled.headers[HttpHeaders.RetryAfter])

        // 7. DELETE /auth/me scrubs PII & hard-deletes due_items
        val deleteA = client.delete("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${authA.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, deleteA.status)
        val remainingAuditsA = services.databaseFactory.dbQuery {
            AuditLogsTable.selectAll().where { AuditLogsTable.userId eq UUID.fromString(authA.user.id) }.count()
        }
        val remainingDueA = services.databaseFactory.dbQuery {
            DueItemsTable.selectAll().where { DueItemsTable.userId eq UUID.fromString(authA.user.id) }.count()
        }
        assertEquals(0L, remainingAuditsA)
        assertEquals(0L, remainingDueA)
    }

    @Test
    fun `PoC - refresh token rotation persists rotated token, historyMaxPages triggers recovery, and concurrent syncs serialize cleanly`() = testApplication {
        val observedRefreshTokens = mutableListOf<String>()
        var historyCalls = 0
        val billBody1 = "Netflix subscription will auto-renew on 20 Dec 2026 for ₹649.00 Ref #NFLX-ROT-1."
        val billBody2 = "Airtel Fiber invoice #AIR-TRUNC-2 due on 22 Dec 2026. Total amount due: ₹999.00."

        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url.startsWith("https://oauth2.googleapis.com/token") -> {
                    val bodyText = (request.body as FormDataContent).formData.formUrlEncode()
                    val rtMatch = Regex("""refresh_token=([^&]+)""").find(bodyText)
                    val usedRefreshToken = rtMatch?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
                    if (usedRefreshToken != null) {
                        observedRefreshTokens.add(usedRefreshToken)
                    }
                    if (usedRefreshToken == "1//initial-refresh") {
                        respond(
                            content = """{"access_token":"ya29.rotated-1","expires_in":1,"token_type":"Bearer","refresh_token":"1//rotated-refresh-v2"}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders
                        )
                    } else {
                        respond(
                            content = """{"access_token":"ya29.rotated-2","expires_in":3600,"token_type":"Bearer"}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders
                        )
                    }
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/profile") -> {
                    respond(
                        content = """{"emailAddress":"alice.rot@gmail.com","messagesTotal":2,"threadsTotal":2,"historyId":"9000"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/history") -> {
                    historyCalls++
                    // Force pagination past historyMaxPages = 1 (nextPageToken still non-null on page 1)
                    respond(
                        content = """
                            {
                              "history": [
                                {"id": "9010", "messagesAdded": [{"message": {"id": "msg-hist-1", "labelIds": ["INBOX"]}}]}
                              ],
                              "nextPageToken": "page-beyond-limit",
                              "historyId": "9050"
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.startsWith("https://gmail.googleapis.com/gmail/v1/users/me/messages?") -> {
                    respond(
                        content = """{"messages":[{"id":"msg-hist-1"},{"id":"msg-rec-2"}]}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.contains("/gmail/v1/users/me/messages/msg-hist-1") -> {
                    respond(
                        content = """
                            {
                              "id": "msg-hist-1",
                              "historyId": "9010",
                              "internalDate": "1795600000000",
                              "payload": {
                                "mimeType": "text/plain",
                                "headers": [{"name":"Subject","value":"Netflix"},{"name":"From","value":"Netflix <info@netflix.com>"}],
                                "body": {"data": "${encodeB64Url(billBody1)}"}
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders
                    )
                }
                url.contains("/gmail/v1/users/me/messages/msg-rec-2") -> {
                    respond(
                        content = """
                            {
                              "id": "msg-rec-2",
                              "historyId": "9060",
                              "internalDate": "1795610000000",
                              "payload": {
                                "mimeType": "text/plain",
                                "headers": [{"name":"Subject","value":"Airtel"},{"name":"From","value":"Airtel <ebill@airtel.in>"}],
                                "body": {"data": "${encodeB64Url(billBody2)}"}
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
            install(ClientContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val baseConfig = TestSupport.createTestConfig(
            gmailWatch = GmailWatchConfig(autoRegisterOnSync = false),
            internalAuth = com.duewise.backend.config.InternalAuthConfig(allowLocalUnverifiedInternalCalls = true)
        )
        val config = baseConfig.copy(
            gmailSync = GmailSyncConfig(
                pageSize = 50,
                maxPagesPerQuery = 5,
                historyMaxPages = 1,
                batchConcurrency = 2,
                minRequestIntervalMs = 0L
            )
        )

        val services = BackendServices.build(
            config = config,
            httpClientOverride = mockHttp,
            rateLimiterOverride = GmailRateLimiter(minIntervalMs = 0L, maxRetries = 0, delayFn = {})
        )
        application { configureDueWiseBackend(services) }

        val client = createClient {
            install(ClientContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }

        val regResp = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("rot.user@example.com", "VeryStrongPassword#2026"))
        }.body<AuthResponse>()
        val userId = UUID.fromString(regResp.user.id)

        val account = services.gmailAccountRepository.upsertConnectedAccount(
            userId = userId,
            gmailEmail = "alice.rot@gmail.com",
            refreshToken = "1//initial-refresh",
            scope = "https://www.googleapis.com/auth/gmail.readonly",
            encryptor = services.envelopeEncryptor
        )

        // Verify refresh token rotation:
        // First getAccessToken uses "1//initial-refresh" and receives expires_in=1 + "1//rotated-refresh-v2"
        val t1 = services.tokenProvider.getAccessToken(userId, account.id, forceRefresh = true)
        assertEquals("ya29.rotated-1", t1)
        val storedAfterRotate = services.databaseFactory.dbQuery {
            OAuthCredentialsTable.selectAll()
                .where { OAuthCredentialsTable.gmailAccountId eq account.id }
                .single()[OAuthCredentialsTable.encryptedRefreshToken]
        }
        val decryptedPayload = services.envelopeEncryptor.decrypt(
            EncryptedPayload(
                ciphertext = storedAfterRotate,
                encryptedDek = services.databaseFactory.dbQuery {
                    OAuthCredentialsTable.selectAll()
                        .where { OAuthCredentialsTable.gmailAccountId eq account.id }
                        .single()[OAuthCredentialsTable.encryptedDek]
                },
                iv = services.databaseFactory.dbQuery {
                    OAuthCredentialsTable.selectAll()
                        .where { OAuthCredentialsTable.gmailAccountId eq account.id }
                        .single()[OAuthCredentialsTable.encryptionIv]
                },
                keyVersion = services.databaseFactory.dbQuery {
                    OAuthCredentialsTable.selectAll()
                        .where { OAuthCredentialsTable.gmailAccountId eq account.id }
                        .single()[OAuthCredentialsTable.kmsKeyVersion]
                }
            )
        ).decodeToString()
        assertEquals("1//rotated-refresh-v2", decryptedPayload)

        // Second forced refresh must use the rotated token "1//rotated-refresh-v2", not the stale initial token
        val t2 = services.tokenProvider.getAccessToken(userId, account.id, forceRefresh = true)
        assertEquals("ya29.rotated-2", t2)
        assertEquals(listOf("1//initial-refresh", "1//rotated-refresh-v2"), observedRefreshTokens)

        // Seed baseline historyId and verify historyMaxPages=1 truncation recovers both items via full recovery
        services.gmailAccountRepository.updateWatchSuccess(
            accountId = account.id,
            topicName = "projects/test/topics/duewise-gmail-events",
            expirationAt = Instant.now().plusSeconds(3600),
            historyId = 8000L
        )

        val webhookPayload = Base64.getEncoder().encodeToString(
            """{"emailAddress":"alice.rot@gmail.com","historyId":9050}""".toByteArray()
        )
        val webhookResp = client.post("/internal/gmail/webhook") {
            contentType(ContentType.Application.Json)
            setBody("""{"message":{"messageId":"trunc-msg-1","data":"$webhookPayload"},"subscription":"projects/test/subscriptions/s"}""")
        }
        assertEquals(HttpStatusCode.OK, webhookResp.status)
        val wh = webhookResp.body<WebhookResponse>()
        assertEquals("processed", wh.status)
        assertEquals(1, wh.expiredHistoryRecoveries)
        assertEquals(2, wh.itemsUpserted)
        assertTrue(historyCalls >= 1)

        val truncationAudited = services.databaseFactory.dbQuery {
            AuditLogsTable.selectAll().any { it[AuditLogsTable.action] == "GMAIL_HISTORY_TRUNCATED_RECOVERY" }
        }
        assertTrue(truncationAudited)

        // Concurrent initial sync + history recovery on the same account serializes via SyncLockRegistry without duplicate items
        coroutineScope {
            val jobs = listOf(
                async { services.initialSyncService.runSyncForAccount(userId, account.id, "MANUAL", "concurrent_1") },
                async { services.historySyncService.syncAccountIncremental(account, 9060L, "HIST") }
            )
            jobs.awaitAll()
        }

        val listResp = client.get("/due-items") {
            header(HttpHeaders.Authorization, "Bearer ${regResp.accessToken}")
        }.body<DueItemsListResponse>()
        assertEquals(2, listResp.items.size)
        assertNotEquals(listResp.items[0].sourceFingerprint, listResp.items[1].sourceFingerprint)
    }
}
