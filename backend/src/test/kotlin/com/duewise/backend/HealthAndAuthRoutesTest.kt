package com.duewise.backend

import com.duewise.backend.db.AuditLogsTable
import com.duewise.backend.db.GmailAccountsTable
import com.duewise.backend.routes.ApiErrorResponse
import com.duewise.backend.routes.AuthResponse
import com.duewise.backend.routes.DeleteAccountResponse
import com.duewise.backend.routes.HealthResponse
import com.duewise.backend.routes.LoginRequest
import com.duewise.backend.routes.LogoutRequest
import com.duewise.backend.routes.LogoutResponse
import com.duewise.backend.routes.ReadinessResponse
import com.duewise.backend.routes.RefreshTokenRequest
import com.duewise.backend.routes.RegisterRequest
import com.duewise.backend.routes.UserProfileDto
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import org.jetbrains.exposed.sql.selectAll
import org.junit.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HealthAndAuthRoutesTest {

    @Test
    fun `health and readiness endpoints report UP and READY`() = testApplication {
        val services = BackendServices.build(TestSupport.createTestConfig())
        application {
            configureDueWiseBackend(services)
        }

        val client = createClient {
            install(ContentNegotiation) { json() }
        }

        val healthResp = client.get("/health")
        assertEquals(HttpStatusCode.OK, healthResp.status)
        val health = healthResp.body<HealthResponse>()
        assertEquals("UP", health.status)
        assertEquals("duewise-backend", health.service)

        val readyResp = client.get("/health/ready")
        assertEquals(HttpStatusCode.OK, readyResp.status)
        val ready = readyResp.body<ReadinessResponse>()
        assertEquals("READY", ready.status)
        assertEquals("UP", ready.database)
    }

    @Test
    fun `register login me and audit trail enforce validation and tenant auth`() = testApplication {
        val services = BackendServices.build(TestSupport.createTestConfig())
        application {
            configureDueWiseBackend(services)
        }

        val client = createClient {
            install(ContentNegotiation) { json() }
        }

        // 1. Weak password rejected
        val weakResp = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest(email = "Alice@Example.com", password = "short"))
        }
        assertEquals(HttpStatusCode.BadRequest, weakResp.status)
        assertEquals("weak_password", weakResp.body<ApiErrorResponse>().error)

        // 2. Valid registration succeeds (normalizing email)
        val regResp = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(
                RegisterRequest(
                    email = "  Alice@Example.com ",
                    password = "VeryStrongPassword#2026",
                    displayName = "Alice",
                    timezone = "Asia/Kolkata",
                    defaultCurrency = "₹"
                )
            )
        }
        assertEquals(HttpStatusCode.Created, regResp.status)
        val auth = regResp.body<AuthResponse>()
        assertEquals("alice@example.com", auth.user.email)
        assertEquals("Asia/Kolkata", auth.user.timezone)
        assertTrue(auth.accessToken.isNotBlank())
        assertFalse(auth.refreshToken.isNullOrBlank())

        // 3. Duplicate registration returns 409 Conflict
        val dupResp = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest(email = "alice@example.com", password = "VeryStrongPassword#2026"))
        }
        assertEquals(HttpStatusCode.Conflict, dupResp.status)

        // 4. Unauthenticated /auth/me fails with 401
        val unauthMe = client.get("/auth/me")
        assertEquals(HttpStatusCode.Unauthorized, unauthMe.status)

        // 5. Authenticated /auth/me succeeds
        val meResp = client.get("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, meResp.status)
        val profile = meResp.body<UserProfileDto>()
        assertEquals(auth.user.id, profile.id)
        assertEquals("alice@example.com", profile.email)

        // 6. Wrong password login returns 401
        val badLogin = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(email = "alice@example.com", password = "WrongPassword#2026"))
        }
        assertEquals(HttpStatusCode.Unauthorized, badLogin.status)

        // 7. Correct login succeeds
        val goodLogin = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(email = "ALICE@example.com", password = "VeryStrongPassword#2026"))
        }
        assertEquals(HttpStatusCode.OK, goodLogin.status)
        val loginBody = goodLogin.body<AuthResponse>()
        assertNotNull(loginBody.accessToken)
        assertFalse(loginBody.refreshToken.isNullOrBlank())

        // 8. Verify audit logs recorded register + failed login + success login
        val actions = services.databaseFactory.dbQuery {
            AuditLogsTable.selectAll().map { it[AuditLogsTable.action] }
        }
        assertEquals(listOf("USER_REGISTERED", "USER_LOGIN_FAILED", "USER_LOGIN_SUCCESS"), actions)
    }

    @Test
    fun `refresh token rotates single-use tokens, logout revokes session, and delete me purges account`() = testApplication {
        val services = BackendServices.build(TestSupport.createTestConfig())
        application {
            configureDueWiseBackend(services)
        }

        val client = createClient {
            install(ContentNegotiation) { json() }
        }

        val regResp = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("bob.session@example.com", "VeryStrongPassword#2026", "Bob", "UTC", "$"))
        }
        assertEquals(HttpStatusCode.Created, regResp.status)
        val initial = regResp.body<AuthResponse>()
        val firstRefresh = requireNotNull(initial.refreshToken)

        // Rotate refresh token once
        val rotatedResp = client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody(RefreshTokenRequest(firstRefresh))
        }
        assertEquals(HttpStatusCode.OK, rotatedResp.status)
        val rotated = rotatedResp.body<AuthResponse>()
        val secondRefresh = requireNotNull(rotated.refreshToken)
        assertNotEquals(firstRefresh, secondRefresh)

        // Reusing old refresh token must fail with 401
        val replayResp = client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody(RefreshTokenRequest(firstRefresh))
        }
        assertEquals(HttpStatusCode.Unauthorized, replayResp.status)

        // Logout revokes second refresh token
        val logoutResp = client.post("/auth/logout") {
            header(HttpHeaders.Authorization, "Bearer ${rotated.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(LogoutRequest(refreshToken = secondRefresh))
        }
        assertEquals(HttpStatusCode.OK, logoutResp.status)
        assertTrue(logoutResp.body<LogoutResponse>().loggedOut)

        val refreshAfterLogout = client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody(RefreshTokenRequest(secondRefresh))
        }
        assertEquals(HttpStatusCode.Unauthorized, refreshAfterLogout.status)

        // Login again, attach a Gmail account, then DELETE /auth/me
        val login2 = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest("bob.session@example.com", "VeryStrongPassword#2026"))
        }.body<AuthResponse>()

        services.gmailAccountRepository.upsertConnectedAccount(
            userId = UUID.fromString(login2.user.id),
            gmailEmail = "bob.gmail@gmail.com",
            refreshToken = "refresh-xyz",
            scope = "openid https://www.googleapis.com/auth/gmail.readonly",
            encryptor = services.envelopeEncryptor
        )

        val deleteResp = client.delete("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${login2.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, deleteResp.status)
        val deleteBody = deleteResp.body<DeleteAccountResponse>()
        assertTrue(deleteBody.deleted)
        assertEquals(1, deleteBody.revokedGmailAccounts)

        // Subsequent /auth/me with old JWT fails with 401 because user is deleted
        val meAfterDelete = client.get("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${login2.accessToken}")
        }
        assertEquals(HttpStatusCode.Unauthorized, meAfterDelete.status)

        val disconnectedAccounts = services.databaseFactory.dbQuery {
            GmailAccountsTable.selectAll().map { it[GmailAccountsTable.status] }
        }
        assertEquals(listOf("DISCONNECTED"), disconnectedAccounts)
    }
}
