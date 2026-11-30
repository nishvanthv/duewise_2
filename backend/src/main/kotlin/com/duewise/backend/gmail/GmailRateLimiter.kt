package com.duewise.backend.gmail

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

class GmailUnauthorizedException(message: String) : RuntimeException(message)

class GmailRateLimitException(
    val statusCode: Int,
    val retryAfterSeconds: Long?,
    message: String
) : RuntimeException(message)

class GmailTransientException(
    val statusCode: Int,
    message: String
) : RuntimeException(message)

class GmailPermissionException(
    val reason: String,
    message: String
) : RuntimeException(message)

class GmailApiException(
    val statusCode: Int,
    message: String
) : RuntimeException(message)

class GmailHistoryExpiredException(message: String) : RuntimeException(message)

class GmailMessageNotFoundException(message: String) : RuntimeException(message)

/**
 * Coordinates per-account request pacing and exponential backoff retries for Gmail API calls.
 */
class GmailRateLimiter(
    private val minIntervalMs: Long = 50L,
    private val maxRetries: Int = 4,
    private val baseBackoffMs: Long = 350L,
    private val maxBackoffMs: Long = 15_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) }
) {
    private val accountLocks = ConcurrentHashMap<UUID, Mutex>()
    private val lastRequestAt = ConcurrentHashMap<UUID, Long>()
    private val maxTrackedAccounts = 10_000

    suspend fun <T> execute(
        accountId: UUID,
        onUnauthorizedRefresh: (suspend () -> Unit)? = null,
        block: suspend () -> T
    ): T {
        var refreshedAuth = false
        var attempt = 0

        while (true) {
            paceAccount(accountId)
            try {
                return block()
            } catch (unauth: GmailUnauthorizedException) {
                if (!refreshedAuth && onUnauthorizedRefresh != null) {
                    refreshedAuth = true
                    onUnauthorizedRefresh()
                    continue
                }
                throw unauth
            } catch (rateLimit: GmailRateLimitException) {
                if (attempt >= maxRetries) throw rateLimit
                val waitMs = computeBackoffMs(attempt, rateLimit.retryAfterSeconds)
                attempt++
                delayFn(waitMs)
            } catch (transient: GmailTransientException) {
                if (attempt >= maxRetries) throw transient
                val waitMs = computeBackoffMs(attempt, null)
                attempt++
                delayFn(waitMs)
            }
        }
    }

    fun evict(accountId: UUID) {
        accountLocks.remove(accountId)
        lastRequestAt.remove(accountId)
    }

    private suspend fun paceAccount(accountId: UUID) {
        if (minIntervalMs <= 0L) return
        if (accountLocks.size >= maxTrackedAccounts && !accountLocks.containsKey(accountId)) {
            lastRequestAt.minByOrNull { it.value }?.key?.let { oldestId ->
                evict(oldestId)
            }
        }
        val mutex = accountLocks.computeIfAbsent(accountId) { Mutex() }
        mutex.withLock {
            val now = clockMs()
            val last = lastRequestAt[accountId] ?: 0L
            val elapsed = now - last
            if (elapsed < minIntervalMs) {
                delayFn(minIntervalMs - elapsed)
            }
            lastRequestAt[accountId] = clockMs()
        }
    }

    private fun computeBackoffMs(attempt: Int, retryAfterSeconds: Long?): Long {
        if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
            return (retryAfterSeconds * 1000L).coerceAtMost(30_000L)
        }
        val exp = baseBackoffMs shl attempt.coerceAtMost(6)
        val jitter = Random.nextLong(0L, (baseBackoffMs / 2).coerceAtLeast(1L))
        return (exp + jitter).coerceAtMost(maxBackoffMs)
    }
}

/**
 * Shared bounded per-account and per-user mutex registry coordinating initial/manual syncs,
 * Pub/Sub history syncs, and cross-account due-item deduplication without deadlocks.
 */
class SyncLockRegistry(
    private val maxEntries: Int = 10_000
) {
    private val accountLocks = ConcurrentHashMap<UUID, Mutex>()
    private val userLocks = ConcurrentHashMap<UUID, Mutex>()

    fun accountLock(accountId: UUID): Mutex {
        if (accountLocks.size >= maxEntries && !accountLocks.containsKey(accountId)) {
            accountLocks.entries.firstOrNull { !it.value.isLocked }?.key?.let { accountLocks.remove(it) }
        }
        return accountLocks.computeIfAbsent(accountId) { Mutex() }
    }

    fun userLock(userId: UUID): Mutex {
        if (userLocks.size >= maxEntries && !userLocks.containsKey(userId)) {
            userLocks.entries.firstOrNull { !it.value.isLocked }?.key?.let { userLocks.remove(it) }
        }
        return userLocks.computeIfAbsent(userId) { Mutex() }
    }

    fun evictAccount(accountId: UUID) {
        val lock = accountLocks[accountId]
        if (lock == null || !lock.isLocked) {
            accountLocks.remove(accountId)
        }
    }

    fun evictUser(userId: UUID) {
        val lock = userLocks[userId]
        if (lock == null || !lock.isLocked) {
            userLocks.remove(userId)
        }
    }
}
