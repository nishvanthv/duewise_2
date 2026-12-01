package com.duewise.backend.db

import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.time.Instant
import java.util.UUID

data class SyncJobRecord(
    val id: UUID,
    val userId: UUID,
    val gmailAccountId: UUID,
    val jobType: String,
    val idempotencyKey: String,
    val status: String,
    val attemptCount: Int,
    val maxAttempts: Int,
    val messagesScanned: Int,
    val itemsUpserted: Int,
    val lastError: String?,
    val nextRunAt: Instant,
    val startedAt: Instant?,
    val finishedAt: Instant?,
    val createdAt: Instant
)

data class ProcessedMessageRef(
    val gmailMessageId: String,
    val historyId: Long?,
    val internalDateMs: Long?,
    val parserVersion: Int,
    val matchedDueItemId: UUID?
)

class SyncJobRepository(private val db: DatabaseFactory) {

    suspend fun createOrReuseJob(
        userId: UUID,
        gmailAccountId: UUID,
        jobType: String,
        idempotencyKey: String,
        maxAttempts: Int = 5
    ): SyncJobRecord {
        val now = Instant.now()
        return db.dbQuery(userId) {
            val existingByKey = SyncJobsTable
                .selectAll()
                .where { SyncJobsTable.idempotencyKey eq idempotencyKey }
                .singleOrNull()
            if (existingByKey != null) {
                return@dbQuery existingByKey.toRecord()
            }

            // If an identical PENDING/RUNNING job already exists for this account, coalesce to it
            val activeJob = SyncJobsTable
                .selectAll()
                .where {
                    (SyncJobsTable.userId eq userId) and
                        (SyncJobsTable.gmailAccountId eq gmailAccountId) and
                        (SyncJobsTable.status inList listOf("PENDING", "RUNNING"))
                }
                .orderBy(SyncJobsTable.createdAt, SortOrder.DESC)
                .firstOrNull()
            if (activeJob != null) {
                return@dbQuery activeJob.toRecord()
            }

            val jobId = UUID.randomUUID()
            SyncJobsTable.insert {
                it[id] = jobId
                it[SyncJobsTable.userId] = userId
                it[SyncJobsTable.gmailAccountId] = gmailAccountId
                it[SyncJobsTable.jobType] = jobType
                it[SyncJobsTable.idempotencyKey] = idempotencyKey.take(160)
                it[status] = "PENDING"
                it[attemptCount] = 0
                it[SyncJobsTable.maxAttempts] = maxAttempts
                it[nextRunAt] = now
                it[startedAt] = null
                it[finishedAt] = null
                it[lastError] = null
                it[messagesScanned] = 0
                it[itemsUpserted] = 0
                it[createdAt] = now
            }

            SyncJobRecord(
                id = jobId,
                userId = userId,
                gmailAccountId = gmailAccountId,
                jobType = jobType,
                idempotencyKey = idempotencyKey.take(160),
                status = "PENDING",
                attemptCount = 0,
                maxAttempts = maxAttempts,
                messagesScanned = 0,
                itemsUpserted = 0,
                lastError = null,
                nextRunAt = now,
                startedAt = null,
                finishedAt = null,
                createdAt = now
            )
        }
    }

    suspend fun getJobById(jobId: UUID): SyncJobRecord? {
        return db.dbQuerySystem {
            SyncJobsTable
                .selectAll()
                .where { SyncJobsTable.id eq jobId }
                .singleOrNull()
                ?.toRecord()
        }
    }

    suspend fun listDueRetryJobs(now: Instant = Instant.now(), limit: Int = 25): List<SyncJobRecord> {
        return db.dbQuerySystem {
            SyncJobsTable
                .selectAll()
                .where {
                    (SyncJobsTable.status eq "PENDING") and
                        (SyncJobsTable.nextRunAt lessEq now)
                }
                .orderBy(SyncJobsTable.nextRunAt, SortOrder.ASC)
                .limit(limit.coerceIn(1, 100))
                .map { it.toRecord() }
        }
    }

    suspend fun markRunning(jobId: UUID, accountId: UUID): Int {
        val now = Instant.now()
        return db.dbQuerySystem {
            val currentAttempt = SyncJobsTable
                .selectAll()
                .where { SyncJobsTable.id eq jobId }
                .singleOrNull()
                ?.get(SyncJobsTable.attemptCount) ?: 0
            val nextAttempt = currentAttempt + 1

            SyncJobsTable.update({ SyncJobsTable.id eq jobId }) {
                it[status] = "RUNNING"
                it[attemptCount] = nextAttempt
                it[startedAt] = now
                it[lastError] = null
            }

            GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq accountId }) {
                it[lastSyncStatus] = "RUNNING"
                it[lastSyncStartedAt] = now
                it[lastErrorCode] = null
                it[lastErrorMessage] = null
                it[updatedAt] = now
            }
            nextAttempt
        }
    }

    suspend fun markSucceeded(
        jobId: UUID,
        accountId: UUID,
        historyId: Long?,
        messagesScanned: Int,
        itemsUpserted: Int
    ) {
        val now = Instant.now()
        db.dbQuerySystem {
            SyncJobsTable.update({ SyncJobsTable.id eq jobId }) {
                it[status] = "SUCCEEDED"
                it[finishedAt] = now
                it[SyncJobsTable.messagesScanned] = messagesScanned
                it[SyncJobsTable.itemsUpserted] = itemsUpserted
                it[lastError] = null
            }

            val existingHistory = GmailSyncStateTable
                .selectAll()
                .where { GmailSyncStateTable.gmailAccountId eq accountId }
                .singleOrNull()
                ?.get(GmailSyncStateTable.lastHistoryId)

            val resolvedHistory = listOfNotNull(existingHistory, historyId).maxOrNull()

            GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq accountId }) {
                if (resolvedHistory != null) {
                    it[lastHistoryId] = resolvedHistory
                }
                it[lastSyncStatus] = "SUCCEEDED"
                it[lastSyncCompletedAt] = now
                it[lastErrorCode] = null
                it[lastErrorMessage] = null
                it[lastMessagesScanned] = messagesScanned
                it[lastItemsUpserted] = itemsUpserted
                it[updatedAt] = now
            }
        }
    }

    /**
     * Schedules an exponential-backoff retry if attemptCount < maxAttempts,
     * otherwise transitions the job to permanent FAILED (dead-lettered).
     * Returns true if scheduled for retry, false if dead-lettered.
     */
    suspend fun scheduleRetryOrFail(
        jobId: UUID,
        accountId: UUID,
        errorCode: String,
        errorMessage: String,
        retryBaseSeconds: Long = 30L,
        retryMaxSeconds: Long = 900L
    ): Boolean {
        val now = Instant.now()
        return db.dbQuerySystem {
            val row = SyncJobsTable
                .selectAll()
                .where { SyncJobsTable.id eq jobId }
                .singleOrNull()
            val attempts = row?.get(SyncJobsTable.attemptCount) ?: 1
            val maxAttempts = row?.get(SyncJobsTable.maxAttempts) ?: 5

            if (attempts < maxAttempts) {
                val shift = (attempts - 1).coerceIn(0, 10)
                val delaySeconds = (retryBaseSeconds shl shift).coerceAtMost(retryMaxSeconds)
                val nextRun = now.plusSeconds(delaySeconds)

                SyncJobsTable.update({ SyncJobsTable.id eq jobId }) {
                    it[status] = "PENDING"
                    it[nextRunAt] = nextRun
                    it[lastError] = "${errorCode}: ${errorMessage}".take(512)
                }
                GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq accountId }) {
                    it[lastSyncStatus] = "RETRY_SCHEDULED"
                    it[lastErrorCode] = errorCode.take(64)
                    it[lastErrorMessage] = errorMessage.take(512)
                    it[updatedAt] = now
                }
                true
            } else {
                SyncJobsTable.update({ SyncJobsTable.id eq jobId }) {
                    it[status] = "FAILED"
                    it[finishedAt] = now
                    it[lastError] = "${errorCode}: ${errorMessage}".take(512)
                }
                GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq accountId }) {
                    it[lastSyncStatus] = "FAILED"
                    it[lastErrorCode] = errorCode.take(64)
                    it[lastErrorMessage] = errorMessage.take(512)
                    it[updatedAt] = now
                }
                false
            }
        }
    }

    suspend fun markFailed(
        jobId: UUID,
        accountId: UUID,
        errorCode: String,
        errorMessage: String
    ) {
        val now = Instant.now()
        db.dbQuerySystem {
            SyncJobsTable.update({ SyncJobsTable.id eq jobId }) {
                it[status] = "FAILED"
                it[finishedAt] = now
                it[lastError] = "${errorCode}: ${errorMessage}".take(512)
            }

            GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq accountId }) {
                it[lastSyncStatus] = "FAILED"
                it[lastErrorCode] = errorCode.take(64)
                it[lastErrorMessage] = errorMessage.take(512)
                it[updatedAt] = now
            }
        }
    }

    suspend fun getKnownMessageIds(accountId: UUID): Set<String> {
        return db.dbQuerySystem {
            GmailMessageRefsTable
                .selectAll()
                .where { GmailMessageRefsTable.gmailAccountId eq accountId }
                .map { it[GmailMessageRefsTable.gmailMessageId] }
                .toHashSet()
        }
    }

    suspend fun findKnownMessageIds(accountId: UUID, candidateIds: Collection<String>): Set<String> {
        if (candidateIds.isEmpty()) return emptySet()
        val uniqueCandidates = candidateIds.map { it.take(128) }.distinct()
        return db.dbQuerySystem {
            val found = hashSetOf<String>()
            for (chunk in uniqueCandidates.chunked(500)) {
                GmailMessageRefsTable
                    .selectAll()
                    .where {
                        (GmailMessageRefsTable.gmailAccountId eq accountId) and
                            (GmailMessageRefsTable.gmailMessageId inList chunk)
                    }
                    .forEach { row ->
                        found.add(row[GmailMessageRefsTable.gmailMessageId])
                    }
            }
            found
        }
    }

    suspend fun recordMessageRefs(
        userId: UUID,
        accountId: UUID,
        refs: List<ProcessedMessageRef>
    ) {
        if (refs.isEmpty()) return
        val now = Instant.now()

        db.dbQuery(userId) {
            val dedupedRefs = refs.distinctBy { it.gmailMessageId.take(128) }
            val candidateIds = dedupedRefs.map { it.gmailMessageId.take(128) }
            val existingIds = hashSetOf<String>()
            for (chunk in candidateIds.chunked(500)) {
                GmailMessageRefsTable
                    .selectAll()
                    .where {
                        (GmailMessageRefsTable.gmailAccountId eq accountId) and
                            (GmailMessageRefsTable.gmailMessageId inList chunk)
                    }
                    .forEach { row ->
                        existingIds.add(row[GmailMessageRefsTable.gmailMessageId])
                    }
            }

            for (ref in dedupedRefs) {
                val boundedId = ref.gmailMessageId.take(128)
                if (boundedId in existingIds) continue
                existingIds.add(boundedId)
                GmailMessageRefsTable.insert {
                    it[id] = UUID.randomUUID()
                    it[GmailMessageRefsTable.userId] = userId
                    it[GmailMessageRefsTable.gmailAccountId] = accountId
                    it[gmailMessageId] = boundedId
                    it[historyId] = ref.historyId
                    it[internalDateMs] = ref.internalDateMs
                    it[parserVersion] = ref.parserVersion
                    it[matchedDueItemId] = ref.matchedDueItemId
                    it[processedAt] = now
                }
            }
        }
    }

    suspend fun listRecentJobsForUser(userId: UUID, limit: Int = 20): List<SyncJobRecord> {
        return db.dbQuery(userId) {
            SyncJobsTable
                .selectAll()
                .where { SyncJobsTable.userId eq userId }
                .orderBy(SyncJobsTable.createdAt, SortOrder.DESC)
                .limit(limit.coerceIn(1, 100))
                .map { it.toRecord() }
        }
    }

    private fun ResultRow.toRecord(): SyncJobRecord {
        return SyncJobRecord(
            id = this[SyncJobsTable.id],
            userId = this[SyncJobsTable.userId],
            gmailAccountId = this[SyncJobsTable.gmailAccountId],
            jobType = this[SyncJobsTable.jobType],
            idempotencyKey = this[SyncJobsTable.idempotencyKey],
            status = this[SyncJobsTable.status],
            attemptCount = this[SyncJobsTable.attemptCount],
            maxAttempts = this[SyncJobsTable.maxAttempts],
            messagesScanned = this[SyncJobsTable.messagesScanned],
            itemsUpserted = this[SyncJobsTable.itemsUpserted],
            lastError = this[SyncJobsTable.lastError],
            nextRunAt = this[SyncJobsTable.nextRunAt],
            startedAt = this[SyncJobsTable.startedAt],
            finishedAt = this[SyncJobsTable.finishedAt],
            createdAt = this[SyncJobsTable.createdAt]
        )
    }
}
