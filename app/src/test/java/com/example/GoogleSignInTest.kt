package com.example

import android.app.Application
import android.os.Bundle
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialResponse
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AesGcmJvmTokenCipher
import com.example.data.local.DueItemRepository
import com.example.data.local.DueWiseDatabase
import com.example.data.local.InMemorySessionBackingStore
import com.example.data.local.SessionManager
import com.example.data.remote.ApiResult
import com.example.data.remote.BackendClientFactory
import com.example.data.remote.NetworkMonitor
import com.example.data.sync.CloudSyncRepository
import com.example.scanner.GoogleSignInCoordinator
import com.example.scanner.GoogleSignInOutcome
import com.example.ui.CloudAccountState
import com.example.ui.components.AccountAuthSheet
import com.example.ui.theme.DueWiseTheme
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class GoogleSignInTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class AlwaysOnlineMonitor : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val isOnline: StateFlow<Boolean> = state
        override fun isCurrentlyOnline(): Boolean = true
    }

    @Test
    fun `GoogleSignInCoordinator parses GoogleIdTokenCredential, rejects blank config, and generates unique nonces`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()

            val nonce1 = GoogleSignInCoordinator.generateSecureRandomNonce()
            val nonce2 = GoogleSignInCoordinator.generateSecureRandomNonce()
            assertTrue(nonce1.length >= 32)
            assertNotEquals(nonce1, nonce2)
            assertTrue(!nonce1.contains("+") && !nonce1.contains("/") && !nonce1.contains("="))

            val unconfigured = GoogleSignInCoordinator(appContext = app, webClientId = "")
            val notConfiguredOutcome = unconfigured.signInWithGoogle(app)
            assertTrue(notConfiguredOutcome is GoogleSignInOutcome.NotConfigured)

            val bundle = Bundle().apply {
                putString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID", "priya@gmail.com")
                putString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID_TOKEN", "header.payload.sig")
                putString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_DISPLAY_NAME", "Priya")
            }
            val response = GetCredentialResponse(
                CustomCredential(
                    type = GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL,
                    data = bundle
                )
            )

            val parsed = GoogleSignInCoordinator.parseCredentialResponse(response, nonce1)
            assertTrue(parsed is GoogleSignInOutcome.Success)
            val success = parsed as GoogleSignInOutcome.Success
            assertEquals("priya@gmail.com", success.email)
            assertEquals("Priya", success.displayName)
            assertEquals("header.payload.sig", success.idToken)
            assertEquals(nonce1, success.nonce)
        }

    @Test
    fun `CloudSyncRepository signInWithGoogle exchanges ID token with backend and stores JWT session`() =
        runBlocking<Unit> {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = Room.inMemoryDatabaseBuilder(app, DueWiseDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            var capturedBody = ""
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/auth/google") { ex ->
                capturedBody = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
                val body = """
                    {
                      "accessToken": "dw-access-google",
                      "refreshToken": "dw-refresh-google",
                      "tokenType": "Bearer",
                      "expiresInSeconds": 3600,
                      "user": {
                        "id": "u-google-1",
                        "email": "priya@gmail.com",
                        "displayName": "Priya",
                        "timezone": "Asia/Kolkata",
                        "defaultCurrency": "₹",
                        "createdAt": "2026-12-06T00:00:00Z"
                      }
                    }
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(201, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()
            try {
                val sessionManager = SessionManager(InMemorySessionBackingStore(), AesGcmJvmTokenCipher())
                val api = BackendClientFactory.create(
                    sessionManager = sessionManager,
                    baseUrl = "http://127.0.0.1:${server.address.port}/",
                    allowLoopbackCleartext = true
                )
                val repo = CloudSyncRepository(
                    api = api,
                    sessionManager = sessionManager,
                    dueItemRepository = DueItemRepository(db.dueItemDao()),
                    networkMonitor = AlwaysOnlineMonitor()
                )

                val result = repo.signInWithGoogle(
                    idToken = "google-id-token-xyz",
                    nonce = "nonce-999",
                    timezone = "Asia/Kolkata",
                    defaultCurrency = "₹"
                )
                assertTrue(result is ApiResult.Success)
                val session = (result as ApiResult.Success).data
                assertEquals("u-google-1", session.userId)
                assertEquals("priya@gmail.com", session.email)
                assertEquals("dw-access-google", session.accessToken)
                assertTrue(capturedBody.contains("google-id-token-xyz"))
                assertTrue(capturedBody.contains("nonce-999"))
            } finally {
                server.stop(0)
                db.close()
            }
        }

    @Test
    fun `AccountAuthSheet shows Continue with Google button and triggers callback`() {
        var clickedCurrency: String? = null
        composeRule.setContent {
            DueWiseTheme {
                AccountAuthSheet(
                    cloud = CloudAccountState(isSignedIn = false),
                    defaultCurrency = "₹",
                    onDismiss = {},
                    onLogin = { _, _ -> },
                    onRegister = { _, _, _, _ -> },
                    onSyncNow = {},
                    onLogout = {},
                    onDeleteAccount = {},
                    onClearError = {},
                    onGoogleSignIn = { clickedCurrency = it }
                )
            }
        }

        composeRule.onNodeWithTag("auth_google_button").assertIsDisplayed()
        composeRule.onNodeWithTag("auth_google_button").performClick()
        assertEquals("₹", clickedCurrency)
    }
}
