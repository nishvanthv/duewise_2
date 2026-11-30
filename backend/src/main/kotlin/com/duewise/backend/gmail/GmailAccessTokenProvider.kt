package com.duewise.backend.gmail

import com.duewise.backend.db.GmailAccountRepository
import com.duewise.backend.security.EnvelopeEncryptor
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private data class CachedAccessToken(
    val accessToken: String,
    val expiresAt: Instant
)

/**
 * In-memory short-lived access token cache backed by envelope-encrypted refresh tokens
 * stored in PostgreSQL. Access tokens are never persisted on disk or logged.
 */
class GmailAccessTokenProvider(
    private val accountRepository: GmailAccountRepository,
    private val googleOAuthClient: GoogleOAuthClient,
    private val encryptor: EnvelopeEncryptor
) {
    private val cache = ConcurrentHashMap<UUID, CachedAccessToken>()
    private val refreshLocks = ConcurrentHashMap<UUID, Mutex>()

    suspend fun getAccessToken(
        userId: UUID,
        accountId: UUID,
        forceRefresh: Boolean = false
    ): String {
        val now = Instant.now()
        if (!forceRefresh) {
            val cached = cache[accountId]
            if (cached != null && cached.expiresAt.isAfter(now.plusSeconds(45))) {
                return cached.accessToken
            }
        }

        val lock = refreshLocks.computeIfAbsent(accountId) { Mutex() }
        return lock.withLock {
            val currentNow = Instant.now()
            if (!forceRefresh) {
                val cached = cache[accountId]
                if (cached != null && cached.expiresAt.isAfter(currentNow.plusSeconds(45))) {
                    return@withLock cached.accessToken
                }
            }

            val credential = accountRepository.getDecryptedRefreshToken(userId, accountId, encryptor)
                ?: throw IllegalStateException("Connected Gmail credential not found for account $accountId")

            try {
                val refreshed = googleOAuthClient.refreshAccessToken(credential.refreshToken)
                refreshed.refreshToken?.takeIf { it.isNotBlank() && it != credential.refreshToken }?.let { rotated ->
                    accountRepository.updateRotatedRefreshToken(
                        accountId = accountId,
                        newRefreshToken = rotated,
                        encryptor = encryptor
                    )
                }
                val expiresAt = currentNow.plusSeconds(refreshed.expiresIn.coerceAtLeast(60L))
                cache[accountId] = CachedAccessToken(refreshed.accessToken, expiresAt)
                refreshed.accessToken
            } catch (revoked: OAuthTokenRevokedException) {
                cache.remove(accountId)
                accountRepository.markTokenStatus(
                    accountId = accountId,
                    tokenStatus = "REVOKED",
                    accountStatus = "REAUTH_REQUIRED",
                    errorCode = "invalid_grant",
                    errorMessage = revoked.message
                )
                throw revoked
            }
        }
    }

    fun seedAccessToken(accountId: UUID, accessToken: String, expiresInSeconds: Long) {
        if (accessToken.isBlank()) return
        val expiresAt = Instant.now().plusSeconds(expiresInSeconds.coerceAtLeast(60L))
        cache[accountId] = CachedAccessToken(accessToken, expiresAt)
    }

    fun evict(accountId: UUID) {
        cache.remove(accountId)
        val lock = refreshLocks[accountId]
        if (lock == null || !lock.isLocked) {
            refreshLocks.remove(accountId)
        }
    }
}
