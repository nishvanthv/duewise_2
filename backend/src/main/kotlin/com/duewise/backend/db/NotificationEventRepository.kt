package com.duewise.backend.db

import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.time.Instant
import java.util.Locale
import java.util.UUID

enum class NotificationClaimStatus {
    CLAIMED_NEW,
    CLAIMED_RETRY,
    DUPLICATE_IGNORED
}

data class NotificationClaimResult(
    val status: NotificationClaimStatus,
    val attemptCount: Int
)

class NotificationEventRepository(private val db: DatabaseFactory) {

    /**
     * Atomically claims a Pub/Sub messageId for processing or detects duplicate delivery.
     * Allows re-claiming only if a previous delivery ended in FAILED_RETRYABLE.
     */
    suspend fun claimOrCheckDuplicate(
        pubsubMessageId: String,
        gmailEmail: String,
        historyId: Long,
        subscriptionName: String?
    ): NotificationClaimResult {
        val cleanMsgId = pubsubMessageId.trim().take(160)
        val cleanEmail = gmailEmail.trim().lowercase(Locale.ROOT).take(320)
        val now = Instant.now()

        return db.dbQuerySystem {
            val existing = NotificationEventsTable
                .selectAll()
                .where { NotificationEventsTable.pubsubMessageId eq cleanMsgId }
                .singleOrNull()

            if (existing == null) {
                val inserted = runCatching {
                    NotificationEventsTable.insert {
                        it[id] = UUID.randomUUID()
                        it[NotificationEventsTable.pubsubMessageId] = cleanMsgId
                        it[NotificationEventsTable.gmailEmail] = cleanEmail
                        it[NotificationEventsTable.historyId] = historyId
                        it[receivedAt] = now
                        it[processedAt] = null
                        it[status] = "PROCESSING"
                        it[errorDetail] = null
                        it[attemptCount] = 1
                        it[NotificationEventsTable.subscriptionName] = subscriptionName?.take(256)
                    }
                }.isSuccess
                if (inserted) {
                    return@dbQuerySystem NotificationClaimResult(NotificationClaimStatus.CLAIMED_NEW, 1)
                }
                // Concurrent delivery raced on unique pubsub_message_id -> treat as duplicate
                return@dbQuerySystem NotificationClaimResult(NotificationClaimStatus.DUPLICATE_IGNORED, 1)
            }

            val currentStatus = existing[NotificationEventsTable.status]
            val prevAttempts = existing[NotificationEventsTable.attemptCount]
            if (currentStatus == "FAILED_RETRYABLE") {
                val nextAttempts = prevAttempts + 1
                val updated = NotificationEventsTable.update(
                    where = {
                        (NotificationEventsTable.pubsubMessageId eq cleanMsgId) and
                            (NotificationEventsTable.status eq "FAILED_RETRYABLE")
                    }
                ) {
                    it[status] = "PROCESSING"
                    it[attemptCount] = nextAttempts
                    it[errorDetail] = null
                }
                if (updated == 1) {
                    return@dbQuerySystem NotificationClaimResult(NotificationClaimStatus.CLAIMED_RETRY, nextAttempts)
                }
            }

            NotificationClaimResult(NotificationClaimStatus.DUPLICATE_IGNORED, prevAttempts)
        }
    }

    suspend fun markProcessed(pubsubMessageId: String, detail: String? = null) {
        val now = Instant.now()
        db.dbQuerySystem {
            NotificationEventsTable.update({ NotificationEventsTable.pubsubMessageId eq pubsubMessageId.take(160) }) {
                it[status] = "PROCESSED"
                it[processedAt] = now
                it[errorDetail] = detail?.take(512)
            }
        }
    }

    suspend fun markIgnored(pubsubMessageId: String, reason: String) {
        val now = Instant.now()
        db.dbQuerySystem {
            NotificationEventsTable.update({ NotificationEventsTable.pubsubMessageId eq pubsubMessageId.take(160) }) {
                it[status] = "IGNORED"
                it[processedAt] = now
                it[errorDetail] = reason.take(512)
            }
        }
    }

    suspend fun markFailed(pubsubMessageId: String, retryable: Boolean, errorDetail: String) {
        val now = Instant.now()
        db.dbQuerySystem {
            NotificationEventsTable.update({ NotificationEventsTable.pubsubMessageId eq pubsubMessageId.take(160) }) {
                it[status] = if (retryable) "FAILED_RETRYABLE" else "FAILED"
                it[processedAt] = now
                it[NotificationEventsTable.errorDetail] = errorDetail.take(512)
            }
        }
    }
}
