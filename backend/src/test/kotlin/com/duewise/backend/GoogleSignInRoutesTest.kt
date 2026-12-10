package com.duewise.backend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.duewise.backend.config.GoogleOAuthConfig
import com.duewise.backend.db.AuditLogsTable
import com.duewise.backend.db.UsersTable
import com.duewise.backend.routes.ApiErrorResponse
import com.duewise.backend.routes.AuthResponse
import com.duewise.backend.routes.GoogleSignInRequest
import com.duewise.backend.routes.LoginRequest
import com.duewise.backend.routes.RegisterRequest
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.client.request.delete
import io.ktor.client.request.header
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
import org.junit.Test
import java.security.KeyPair
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleSignInRoutesTest {

    private val clientId = "test-google-client-id.apps.googleusercontent.com"

    private fun signGoogleIdToken(
        keyPair: KeyPair,
        kid: String = "google-kid-1",
        subject: String = "google-sub-1001",
        email: String = "Priya.User@gmail.com",
        emailVerified: Boolean = true,
        name: String? = "Priya User",
        audience: String = clientId,
        issuer: String = "https://accounts.google.com",
        nonce: String? = "nonce-12345",
        issuedAt: Instant = Instant.now().minusSeconds(10),
        expiresAt: Instant = Instant.now().plusSeconds(300)
    ): String {
        val alg = Algorithm.RSA256(keyPair.public as RSAPublicKey, keyPair.private as RSAPrivateKey)
        return JWT.create()
            .withKeyId(kid)
            .withIssuer(issuer)
            .withAudience(audience)
            .withSubject(subject)
            .withClaim("email", email)
            .withClaim("email_verified", emailVerified)
            .apply {
                if (name != null) withClaim("name", name)
                if (nonce != null) withClaim("nonce", nonce)
            }
            .withIssuedAt(Date.from(issuedAt))
            .withExpiresAt(Date.from(expiresAt))
            .sign(alg)
    }

    private fun mockJwksClient(keyPair: KeyPair, kid: String = "google-kid-1"): HttpClient {
        val jwks = OidcTestKeySupport.buildJwksJson(kid to (keyPair.public as RSAPublicKey))
        return HttpClient(MockEngine { _ ->
            respond(
                content = jwks,
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
                    HttpHeaders.CacheControl to listOf("public, max-age=300")
                )
            )
        }) {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
    }

    @Test
    fun `POST auth google verifies ID token, creates and signs in user, links email user, and guards passwordless login`() =
        testApplication {
            val kp = OidcTestKeySupport.generateRsaKeyPair()
            val services = BackendServices.build(
                config = TestSupport.createTestConfig(),
                httpClientOverride = mockJwksClient(kp)
            )
            application {
                configureDueWiseBackend(services)
            }

            val client = createClient {
                install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) { json() }
            }

            // 1. First-time Google sign-in creates a passwordless user
            val token1 = signGoogleIdToken(keyPair = kp, nonce = "nonce-abc")
            val createResp = client.post("/auth/google") {
                contentType(ContentType.Application.Json)
                setBody(
                    GoogleSignInRequest(
                        idToken = token1,
                        nonce = "nonce-abc",
                        timezone = "Asia/Kolkata",
                        defaultCurrency = "₹"
                    )
                )
            }
            assertEquals(HttpStatusCode.Created, createResp.status)
            val createdAuth = createResp.body<AuthResponse>()
            assertEquals("priya.user@gmail.com", createdAuth.user.email)
            assertEquals("Priya User", createdAuth.user.displayName)
            assertEquals("Asia/Kolkata", createdAuth.user.timezone)
            assertTrue(createdAuth.accessToken.isNotBlank())
            assertFalse(createdAuth.refreshToken.isNullOrBlank())

            // Password login on Google-only account is cleanly blocked
            val pwAttempt = client.post("/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest(email = "priya.user@gmail.com", password = "AnyPassword#123"))
            }
            assertEquals(HttpStatusCode.Unauthorized, pwAttempt.status)
            assertEquals("google_sign_in_required", pwAttempt.body<ApiErrorResponse>().error)

            // 2. Subsequent Google sign-in returns 200 for the same user ID
            val token2 = signGoogleIdToken(keyPair = kp, nonce = "nonce-def")
            val repeatResp = client.post("/auth/google") {
                contentType(ContentType.Application.Json)
                setBody(GoogleSignInRequest(idToken = token2, nonce = "nonce-def"))
            }
            assertEquals(HttpStatusCode.OK, repeatResp.status)
            assertEquals(createdAuth.user.id, repeatResp.body<AuthResponse>().user.id)

            // 3. Existing password user signing in with verified Google email gets linked seamlessly
            val regResp = client.post("/auth/register") {
                contentType(ContentType.Application.Json)
                setBody(
                    RegisterRequest(
                        email = "existing.member@gmail.com",
                        password = "StrongPassword#2026",
                        displayName = "Existing Member"
                    )
                )
            }
            assertEquals(HttpStatusCode.Created, regResp.status)
            val existingUserId = regResp.body<AuthResponse>().user.id

            val linkToken = signGoogleIdToken(
                keyPair = kp,
                subject = "google-sub-existing",
                email = "existing.member@gmail.com",
                nonce = "nonce-link"
            )
            val linkedResp = client.post("/auth/google") {
                contentType(ContentType.Application.Json)
                setBody(GoogleSignInRequest(idToken = linkToken, nonce = "nonce-link"))
            }
            assertEquals(HttpStatusCode.OK, linkedResp.status)
            assertEquals(existingUserId, linkedResp.body<AuthResponse>().user.id)

            // Original password still works for the linked account
            val pwAfterLink = client.post("/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest(email = "existing.member@gmail.com", password = "StrongPassword#2026"))
            }
            assertEquals(HttpStatusCode.OK, pwAfterLink.status)

            // 4. Deleting Google user clears google_subject so same Google user can re-register later
            val deleteResp = client.delete("/auth/me") {
                header(HttpHeaders.Authorization, "Bearer ${createdAuth.accessToken}")
            }
            assertEquals(HttpStatusCode.OK, deleteResp.status)

            val deletedSubject = services.databaseFactory.dbQuery {
                UsersTable.selectAll()
                    .where { UsersTable.id eq java.util.UUID.fromString(createdAuth.user.id) }
                    .single()[UsersTable.googleSubject]
            }
            assertNull(deletedSubject)

            val recreateResp = client.post("/auth/google") {
                contentType(ContentType.Application.Json)
                setBody(
                    GoogleSignInRequest(
                        idToken = signGoogleIdToken(keyPair = kp, nonce = "nonce-recreate"),
                        nonce = "nonce-recreate"
                    )
                )
            }
            assertEquals(HttpStatusCode.Created, recreateResp.status)
            assertNotEquals(createdAuth.user.id, recreateResp.body<AuthResponse>().user.id)

            val actions = services.databaseFactory.dbQuery {
                AuditLogsTable.selectAll().map { it[AuditLogsTable.action] }
            }
            assertTrue("USER_GOOGLE_REGISTERED" in actions)
            assertTrue("USER_GOOGLE_LOGIN_SUCCESS" in actions)
        }

    @Test
    fun `POST auth google rejects invalid audience, nonce mismatch, unverified email, expired token, and missing config`() =
        testApplication {
            val kp = OidcTestKeySupport.generateRsaKeyPair()
            val services = BackendServices.build(
                config = TestSupport.createTestConfig(),
                httpClientOverride = mockJwksClient(kp)
            )
            application {
                configureDueWiseBackend(services)
            }

            val client = createClient {
                install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) { json() }
            }

            // Wrong audience
            val badAud = signGoogleIdToken(keyPair = kp, audience = "other-client.apps.googleusercontent.com", nonce = "n1")
            val audResp = client.post("/auth/google") {
                contentType(ContentType.Application.Json)
                setBody(GoogleSignInRequest(idToken = badAud, nonce = "n1"))
            }
            assertEquals(HttpStatusCode.Unauthorized, audResp.status)
            assertEquals("invalid_google_token", audResp.body<ApiErrorResponse>().error)

            // Nonce mismatch
            val badNonce = signGoogleIdToken(keyPair = kp, nonce = "expected-nonce")
            val nonceResp = client.post("/auth/google") {
                contentType(ContentType.Application.Json)
                setBody(GoogleSignInRequest(idToken = badNonce, nonce = "tampered-nonce"))
            }
            assertEquals(HttpStatusCode.Unauthorized, nonceResp.status)

            // Unverified email
            val unverified = signGoogleIdToken(keyPair = kp, emailVerified = false, nonce = "n2")
            val unverifiedResp = client.post("/auth/google") {
                contentType(ContentType.Application.Json)
                setBody(GoogleSignInRequest(idToken = unverified, nonce = "n2"))
            }
            assertEquals(HttpStatusCode.Unauthorized, unverifiedResp.status)

            // Expired token
            val expired = signGoogleIdToken(
                keyPair = kp,
                nonce = "n3",
                issuedAt = Instant.now().minusSeconds(600),
                expiresAt = Instant.now().minusSeconds(120)
            )
            val expiredResp = client.post("/auth/google") {
                contentType(ContentType.Application.Json)
                setBody(GoogleSignInRequest(idToken = expired, nonce = "n3"))
            }
            assertEquals(HttpStatusCode.Unauthorized, expiredResp.status)

            // Unconfigured OAuth Client ID returns 503
            testApplication {
                val baseConfig = TestSupport.createTestConfig()
                val unconfiguredServices = BackendServices.build(
                    config = baseConfig.copy(
                        googleOAuth = GoogleOAuthConfig(
                            clientId = null,
                            clientSecret = null,
                            redirectUri = "http://localhost:8080/gmail/callback",
                            appRedirectUri = "duewise://oauth/callback"
                        )
                    ),
                    httpClientOverride = mockJwksClient(kp)
                )
                application { configureDueWiseBackend(unconfiguredServices) }
                val c = createClient {
                    install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) { json() }
                }
                val resp = c.post("/auth/google") {
                    contentType(ContentType.Application.Json)
                    setBody(GoogleSignInRequest(idToken = badNonce, nonce = "expected-nonce"))
                }
                assertEquals(HttpStatusCode.ServiceUnavailable, resp.status)
                assertEquals("google_auth_not_configured", resp.body<ApiErrorResponse>().error)
            }
        }
}
