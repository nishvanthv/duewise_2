package com.example

import com.example.data.local.AesGcmJvmTokenCipher
import com.example.data.local.InMemorySessionBackingStore
import com.example.data.local.SessionManager
import com.example.data.local.UserSession
import com.example.data.remote.ApiResult
import com.example.data.remote.BackendClientFactory
import com.example.data.remote.LoginRequestDto
import com.example.data.remote.safeApiCall
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

class BackendNetworkingAndAuthTest {

    @Test
    fun `validateBaseUrl enforces HTTPS outside debug loopback`() {
        assertEquals(
            "https://api.duewise.app/",
            BackendClientFactory.validateBaseUrl("https://api.duewise.app", allowLoopbackCleartext = false)
        )
        assertEquals(
            "http://127.0.0.1:8080/",
            BackendClientFactory.validateBaseUrl("http://127.0.0.1:8080", allowLoopbackCleartext = true)
        )

        var rejectedRemoteHttp = false
        try {
            BackendClientFactory.validateBaseUrl("http://api.duewise.app", allowLoopbackCleartext = true)
        } catch (_: SecurityException) {
            rejectedRemoteHttp = true
        }
        assertTrue(rejectedRemoteHttp)

        var rejectedReleaseLoopback = false
        try {
            BackendClientFactory.validateBaseUrl("http://localhost:8080", allowLoopbackCleartext = false)
        } catch (_: SecurityException) {
            rejectedReleaseLoopback = true
        }
        assertTrue(rejectedReleaseLoopback)
    }

    @Test
    fun `SessionManager encrypts tokens at rest and supports update and clear`() = runTest {
        val store = InMemorySessionBackingStore()
        val cipher = AesGcmJvmTokenCipher()
        val manager = SessionManager(store = store, cipher = cipher)

        manager.saveSession(
            UserSession(
                userId = "user-1",
                email = "alice@example.com",
                displayName = "Alice",
                timezone = "Asia/Kolkata",
                defaultCurrency = "₹",
                accessToken = "super-secret-jwt-access",
                refreshToken = "super-secret-refresh-token",
                expiresAtEpochMs = 1_900_000_000_000L
            )
        )
        manager.saveFcmToken("fcm-device-token-secret")

        val rawFields = store.stateFlow.first()
        assertNotNull(rawFields.encryptedAccessToken)
        assertNotNull(rawFields.encryptedRefreshToken)
        assertNotNull(rawFields.encryptedFcmToken)
        assertFalse(rawFields.encryptedAccessToken!!.contains("super-secret-jwt-access"))
        assertFalse(rawFields.encryptedRefreshToken!!.contains("super-secret-refresh-token"))
        assertFalse(rawFields.encryptedFcmToken!!.contains("fcm-device-token-secret"))

        val loaded = manager.currentSession()
        assertNotNull(loaded)
        assertEquals("super-secret-jwt-access", loaded?.accessToken)
        assertEquals("super-secret-refresh-token", loaded?.refreshToken)
        assertEquals("fcm-device-token-secret", manager.getFcmToken())

        manager.updateTokens("rotated-jwt", "rotated-refresh", 1_950_000_000_000L)
        assertEquals("rotated-jwt", manager.currentSession()?.accessToken)
        assertEquals("rotated-refresh", manager.currentSession()?.refreshToken)

        manager.clearSession(keepFcmToken = true)
        assertNull(manager.currentSession())
        assertEquals("fcm-device-token-secret", manager.getFcmToken())
    }

    @Test
    fun `OkHttp TokenAuthenticator refreshes expired JWT once and retries request, or expires session if refresh fails`() = runTest {
        val dueItemsHits = AtomicInteger(0)
        val refreshHits = AtomicInteger(0)
        val transientFlakeHits = AtomicInteger(0)
        val postLoginErrorHits = AtomicInteger(0)
        var failRefresh = false

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/due-items") { ex ->
            val count = dueItemsHits.incrementAndGet()
            val auth = ex.requestHeaders.getFirst("Authorization")
            if (auth == "Bearer expired-token") {
                val body = """{"error":"unauthorized","message":"Token expired"}""".toByteArray(StandardCharsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(401, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } else if (auth == "Bearer fresh-token") {
                val body = """{"items":[],"count":0,"serverTime":"2026-12-01T10:00:00Z"}""".toByteArray(StandardCharsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } else {
                val body = """{"error":"unauthorized","message":"Missing token ($count)"}""".toByteArray(StandardCharsets.UTF_8)
                ex.sendResponseHeaders(401, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }

        server.createContext("/auth/refresh") { ex ->
            refreshHits.incrementAndGet()
            if (failRefresh) {
                val body = """{"error":"invalid_refresh_token","message":"Refresh token revoked."}""".toByteArray(StandardCharsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(401, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } else {
                val body = """
                    {
                      "accessToken": "fresh-token",
                      "refreshToken": "fresh-refresh",
                      "tokenType": "Bearer",
                      "expiresInSeconds": 3600,
                      "user": {
                        "id": "u-1",
                        "email": "alice@example.com",
                        "timezone": "UTC",
                        "defaultCurrency": "₹",
                        "createdAt": "2026-12-01T00:00:00Z"
                      }
                    }
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }

        server.createContext("/gmail/sync/status") { ex ->
            val attempt = transientFlakeHits.incrementAndGet()
            if (attempt == 1) {
                val body = """{"error":"unavailable","message":"Temporary"}""".toByteArray()
                ex.sendResponseHeaders(503, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } else {
                val body = """{"accounts":[],"recentJobs":[]}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }

        server.createContext("/auth/login") { ex ->
            postLoginErrorHits.incrementAndGet()
            val body = """{"error":"invalid_credentials","message":"Invalid email or password."}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(401, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/"
            val sessionManager = SessionManager(InMemorySessionBackingStore(), AesGcmJvmTokenCipher())
            sessionManager.saveSession(
                UserSession(
                    userId = "u-1",
                    email = "alice@example.com",
                    accessToken = "expired-token",
                    refreshToken = "old-refresh"
                )
            )

            val expiredCallbacks = AtomicInteger(0)
            val api = BackendClientFactory.create(
                sessionManager = sessionManager,
                baseUrl = baseUrl,
                allowLoopbackCleartext = true,
                onSessionExpired = { expiredCallbacks.incrementAndGet() }
            )

            // 1. Expired JWT triggers 1 refresh and succeeds on retry
            val listRes = safeApiCall { api.listDueItems() }
            assertTrue(listRes is ApiResult.Success)
            assertEquals(1, refreshHits.get())
            assertEquals(2, dueItemsHits.get())
            assertEquals("fresh-token", sessionManager.currentSession()?.accessToken)
            assertEquals("fresh-refresh", sessionManager.currentSession()?.refreshToken)

            // 2. Idempotent GET retries on 503
            val statusRes = safeApiCall { api.getGmailSyncStatus() }
            assertTrue(statusRes is ApiResult.Success)
            assertEquals(2, transientFlakeHits.get())

            // 3. Non-idempotent POST /auth/login parses ApiErrorDto and does NOT trigger TokenAuthenticator
            val loginErr = safeApiCall { api.login(LoginRequestDto("alice@example.com", "bad")) }
            assertTrue(loginErr is ApiResult.Failure)
            val failure = (loginErr as ApiResult.Failure).error
            assertEquals(401, failure.httpStatus)
            assertEquals("invalid_credentials", failure.errorCode)
            assertEquals("Invalid email or password.", failure.message)
            assertEquals(1, postLoginErrorHits.get())

            // 4. Refresh failure clears session and notifies expiry
            failRefresh = true
            sessionManager.updateTokens("expired-token", "revoked-refresh", 0L)
            val expiredRes = safeApiCall { api.listDueItems() }
            assertTrue(expiredRes is ApiResult.Failure)
            assertEquals(1, expiredCallbacks.get())
            assertNull(sessionManager.currentSession())
        } finally {
            server.stop(0)
        }
    }
}
