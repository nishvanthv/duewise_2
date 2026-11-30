package com.example.data.remote

import com.example.data.local.SessionManager
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

/**
 * Handles HTTP 401 responses by atomically rotating the DueWise refresh token via POST /auth/refresh.
 * Never retries /auth/refresh or unauthenticated auth endpoints to prevent infinite loops.
 */
class TokenAuthenticator(
    private val sessionManager: SessionManager,
    private val refreshCall: suspend (String) -> AuthResponseDto?,
    private val onSessionExpired: () -> Unit = {}
) : Authenticator {

    private val lock = Any()

    override fun authenticate(route: Route?, response: Response): Request? {
        val path = response.request.url.encodedPath
        if (path.endsWith("/auth/login") ||
            path.endsWith("/auth/register") ||
            path.endsWith("/auth/refresh")
        ) {
            return null
        }

        // Prevent infinite loops if a freshly refreshed token is still rejected
        if (responseCount(response) >= 2) {
            return null
        }

        val failedToken = response.request.header("Authorization")
            ?.removePrefix("Bearer ")
            ?.trim()

        synchronized(lock) {
            val currentSession = runBlocking { sessionManager.currentSession() } ?: return null

            // Another concurrent request already refreshed the token; retry with the new one.
            if (!failedToken.isNullOrBlank() && currentSession.accessToken != failedToken) {
                return response.request.newBuilder()
                    .header("Authorization", "Bearer ${currentSession.accessToken}")
                    .build()
            }

            val refreshToken = currentSession.refreshToken?.takeIf { it.isNotBlank() }
            if (refreshToken == null) {
                runBlocking { sessionManager.clearSession() }
                onSessionExpired()
                return null
            }

            val refreshed = runBlocking {
                runCatching { refreshCall(refreshToken) }.getOrNull()
            }

            if (refreshed == null || refreshed.accessToken.isBlank()) {
                runBlocking { sessionManager.clearSession() }
                onSessionExpired()
                return null
            }

            val newExpiresAtMs = System.currentTimeMillis() + (refreshed.expiresInSeconds * 1000L)
            runBlocking {
                sessionManager.updateTokens(
                    accessToken = refreshed.accessToken,
                    refreshToken = refreshed.refreshToken,
                    expiresAtEpochMs = newExpiresAtMs
                )
            }

            return response.request.newBuilder()
                .header("Authorization", "Bearer ${refreshed.accessToken}")
                .build()
        }
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}
