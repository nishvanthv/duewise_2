package com.duewise.backend.security

import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

data class RateLimitDecision(
    val allowed: Boolean,
    val remaining: Int,
    val retryAfterSeconds: Long
)

/**
 * Bounded per-key sliding-window rate limiter to protect authentication endpoints against
 * brute-force and BCrypt CPU-exhaustion attacks.
 */
class SlidingWindowRateLimiter(
    private val maxRequestsPerWindow: Int,
    private val windowMillis: Long = 60_000L,
    private val maxTrackedKeys: Int = 10_000,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val buckets = ConcurrentHashMap<String, ArrayDeque<Long>>()

    fun tryAcquire(rawKey: String): RateLimitDecision {
        if (maxRequestsPerWindow <= 0) {
            return RateLimitDecision(allowed = true, remaining = Int.MAX_VALUE, retryAfterSeconds = 0L)
        }

        val now = clockMs()
        val key = rawKey.trim().lowercase().take(128).ifBlank { "unknown" }

        if (buckets.size >= maxTrackedKeys && !buckets.containsKey(key)) {
            pruneExpiredBuckets(now)
            if (buckets.size >= maxTrackedKeys) {
                buckets.keys.firstOrNull()?.let { buckets.remove(it) }
            }
        }

        val queue = buckets.computeIfAbsent(key) { ArrayDeque() }
        synchronized(queue) {
            val cutoff = now - windowMillis
            while (queue.isNotEmpty() && queue.peekFirst() <= cutoff) {
                queue.removeFirst()
            }

            if (queue.size >= maxRequestsPerWindow) {
                val oldest = queue.peekFirst() ?: now
                val waitMs = (oldest + windowMillis - now).coerceAtLeast(1_000L)
                val retryAfter = ((waitMs + 999L) / 1000L).coerceAtLeast(1L)
                return RateLimitDecision(allowed = false, remaining = 0, retryAfterSeconds = retryAfter)
            }

            queue.addLast(now)
            return RateLimitDecision(
                allowed = true,
                remaining = (maxRequestsPerWindow - queue.size).coerceAtLeast(0),
                retryAfterSeconds = 0L
            )
        }
    }

    private fun pruneExpiredBuckets(now: Long) {
        val cutoff = now - windowMillis
        val iterator = buckets.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            synchronized(entry.value) {
                while (entry.value.isNotEmpty() && entry.value.peekFirst() <= cutoff) {
                    entry.value.removeFirst()
                }
                if (entry.value.isEmpty()) {
                    iterator.remove()
                }
            }
        }
    }
}
