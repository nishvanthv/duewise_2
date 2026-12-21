package com.duewise.backend.db

import com.duewise.backend.gmail.SyncLockRegistry
import com.duewise.engine.deduplication.PaymentDeduplicator
import com.duewise.engine.models.BillingCycle
import com.duewise.engine.models.ClubbablePayment
import com.duewise.engine.models.DueCategory
import com.duewise.engine.models.ParsedTransactionCandidate
import com.duewise.engine.models.SourceType
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.andWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.util.TimeZone
import java.util.UUID

data class DueItemRecord(
    val id: UUID,
    val userId: UUID,
    val gmailAccountId: UUID?,
    val title: String,
    val amount: Double,
    val currencySymbol: String,
    val category: DueCategory,
    val dueDateMs: Long?,
    val billingCycle: BillingCycle,
    val sourceType: SourceType,
    val sourceSender: String,
    val note: String,
    val isPaidOrCompleted: Boolean,
    val sourceFingerprint: String,
    val mergedCount: Int,
    val sourceBadges: Set<String>,
    val referenceKeys: Set<String>,
    val createdAt: Instant,
    val updatedAt: Instant,
    val deletedAt: Instant? = null
)

data class DueItemPatch(
    val title: String? = null,
    val amount: Double? = null,
    val currencySymbol: String? = null,
    val category: DueCategory? = null,
    val dueDateMs: Long? = null,
    val clearDueDate: Boolean = false,
    val billingCycle: BillingCycle? = null,
    val note: String? = null,
    val isPaidOrCompleted: Boolean? = null
)

data class CandidateSyncInput(
    val gmailMessageId: String,
    val historyId: Long?,
    val internalDateMs: Long?,
    val candidate: ParsedTransactionCandidate?
)

data class CandidateUpsertResult(
    val gmailMessageId: String,
    val historyId: Long?,
    val internalDateMs: Long?,
    val matchedDueItemId: UUID?,
    val wasCreatedOrUpdated: Boolean
)

class DueItemCloudRepository(
    private val db: DatabaseFactory,
    private val syncLockRegistry: SyncLockRegistry = SyncLockRegistry()
) {

    suspend fun listForUser(
        userId: UUID,
        category: DueCategory? = null,
        isPaid: Boolean? = null,
        gmailAccountId: UUID? = null,
        updatedAfter: Instant? = null,
        includeDeleted: Boolean = false,
        limit: Int = 100,
        offset: Long = 0L
    ): List<DueItemRecord> {
        return db.dbQuery(userId) {
            val baseQuery = DueItemsTable
                .selectAll()
                .where { DueItemsTable.userId eq userId }

            if (!includeDeleted) {
                baseQuery.andWhere { DueItemsTable.deletedAt.isNull() }
            }
            if (updatedAfter != null) {
                baseQuery.andWhere { DueItemsTable.updatedAt greater updatedAfter }
            }
            if (category != null) {
                baseQuery.andWhere { DueItemsTable.category eq category.name }
            }
            if (isPaid != null) {
                baseQuery.andWhere { DueItemsTable.isPaidOrCompleted eq isPaid }
            }
            if (gmailAccountId != null) {
                baseQuery.andWhere { DueItemsTable.gmailAccountId eq gmailAccountId }
            }

            val rows = baseQuery
                .orderBy(DueItemsTable.updatedAt, SortOrder.ASC)
                .orderBy(DueItemsTable.dueDateMs, SortOrder.ASC)
                .limit(limit.coerceIn(1, 500))
                .offset(offset.coerceAtLeast(0L))
                .toList()

            val refsByItem = loadReferencesByItem(userId, rows.map { it[DueItemsTable.id] })
            rows.map { row -> row.toRecord(refsByItem[row[DueItemsTable.id]].orEmpty()) }
        }
    }

    suspend fun findUsersWithUpcomingDues(
        windowStartMs: Long,
        windowEndMs: Long
    ): Map<UUID, Int> {
        return db.dbQuerySystem {
            DueItemsTable
                .selectAll()
                .where {
                    DueItemsTable.deletedAt.isNull() and
                        (DueItemsTable.isPaidOrCompleted eq false) and
                        DueItemsTable.dueDateMs.isNotNull() and
                        (DueItemsTable.dueDateMs greaterEq windowStartMs) and
                        (DueItemsTable.dueDateMs lessEq windowEndMs)
                }
                .groupingBy { it[DueItemsTable.userId] }
                .eachCount()
        }
    }

    suspend fun getByIdForUser(userId: UUID, itemId: UUID): DueItemRecord? {
        return db.dbQuery(userId) {
            val row = DueItemsTable
                .selectAll()
                .where {
                    (DueItemsTable.id eq itemId) and
                        (DueItemsTable.userId eq userId) and
                        DueItemsTable.deletedAt.isNull()
                }
                .singleOrNull() ?: return@dbQuery null

            val refs = loadReferencesByItem(userId, listOf(itemId))[itemId].orEmpty()
            row.toRecord(refs)
        }
    }

    suspend fun updateForUser(userId: UUID, itemId: UUID, patch: DueItemPatch): DueItemRecord? {
        val now = Instant.now()
        val updatedRows = db.dbQuery(userId) {
            DueItemsTable.update(
                where = {
                    (DueItemsTable.id eq itemId) and
                        (DueItemsTable.userId eq userId) and
                        DueItemsTable.deletedAt.isNull()
                }
            ) { stmt ->
                patch.title?.let { stmt[title] = it.trim().take(255) }
                patch.amount?.let { stmt[amount] = it.toMoneyDecimal() }
                patch.currencySymbol?.let { stmt[currencySymbol] = it.trim().take(8) }
                patch.category?.let { stmt[category] = it.name }
                if (patch.clearDueDate) {
                    stmt[dueDateMs] = null
                } else if (patch.dueDateMs != null) {
                    stmt[dueDateMs] = patch.dueDateMs
                }
                patch.billingCycle?.let { stmt[billingCycle] = it.name }
                patch.note?.let { stmt[note] = it.take(500) }
                patch.isPaidOrCompleted?.let { stmt[isPaidOrCompleted] = it }
                stmt[updatedAt] = now
            }
        }
        return if (updatedRows == 1) getByIdForUser(userId, itemId) else null
    }

    suspend fun softDeleteForUser(userId: UUID, itemId: UUID): Boolean {
        val now = Instant.now()
        val updatedRows = db.dbQuery(userId) {
            DueItemsTable.update(
                where = {
                    (DueItemsTable.id eq itemId) and
                        (DueItemsTable.userId eq userId) and
                        DueItemsTable.deletedAt.isNull()
                }
            ) {
                it[deletedAt] = now
                it[updatedAt] = now
            }
        }
        return updatedRows == 1
    }

    /**
     * Persists parsed financial obligations for a tenant with cross-account & cross-source deduplication.
     * Never stores raw email bodies — only normalized fields, short snippet (<= 280 chars), and reference keys.
     */
    suspend fun upsertParsedCandidates(
        userId: UUID,
        gmailAccountId: UUID,
        userZoneId: String,
        inputs: List<CandidateSyncInput>
    ): List<CandidateUpsertResult> {
        if (inputs.isEmpty()) return emptyList()
        val tz = TimeZone.getTimeZone(userZoneId)
        val now = Instant.now()

        return syncLockRegistry.userLock(userId).withLock {
            var lastError: Exception? = null
            for (attempt in 0 until 2) {
                try {
                    return@withLock db.dbQuery(userId) {
                        upsertParsedCandidatesTx(userId, gmailAccountId, tz, now, inputs)
                    }
                } catch (ex: java.sql.SQLException) {
                    val state = ex.sqlState.orEmpty()
                    if (attempt == 0 && (state == "40001" || state == "23505")) {
                        lastError = ex
                        continue
                    }
                    throw ex
                }
            }
            throw (lastError ?: IllegalStateException("Candidate upsert failed after retry"))
        }
    }

    private fun org.jetbrains.exposed.sql.Transaction.upsertParsedCandidatesTx(
        userId: UUID,
        gmailAccountId: UUID,
        tz: TimeZone,
        now: Instant,
        inputs: List<CandidateSyncInput>
    ): List<CandidateUpsertResult> {
            val existingRows = DueItemsTable
                .selectAll()
                .where { (DueItemsTable.userId eq userId) and DueItemsTable.deletedAt.isNull() }
                .toList()

            val existingRefs = loadReferencesByItem(userId, existingRows.map { it[DueItemsTable.id] })
                .mapValues { it.value.toMutableSet() }
                .toMutableMap()

            // Also track soft-deleted fingerprints so we respect unique constraint (user_id, source_fingerprint)
            val allFingerprints = DueItemsTable
                .selectAll()
                .where { DueItemsTable.userId eq userId }
                .associate { it[DueItemsTable.sourceFingerprint] to it[DueItemsTable.id] }
                .toMutableMap()

            data class MutableExistingItem(
                val id: UUID,
                var title: String,
                val amount: Double,
                val currencySymbol: String,
                val category: DueCategory,
                var dueDateMs: Long?,
                val sourceSender: String,
                var mergedCount: Int,
                val badges: MutableSet<String>,
                val referenceKeys: MutableSet<String>,
                val createdAtMs: Long,
                val sourceFingerprint: String
            )

            val workingSet = existingRows.map { row ->
                val itemId = row[DueItemsTable.id]
                MutableExistingItem(
                    id = itemId,
                    title = row[DueItemsTable.title],
                    amount = row[DueItemsTable.amount].toDouble(),
                    currencySymbol = row[DueItemsTable.currencySymbol],
                    category = DueCategory.valueOf(row[DueItemsTable.category]),
                    dueDateMs = row[DueItemsTable.dueDateMs],
                    sourceSender = row[DueItemsTable.sourceSender],
                    mergedCount = row[DueItemsTable.mergedCount],
                    badges = parseBadges(row[DueItemsTable.sourceBadges]).toMutableSet(),
                    referenceKeys = existingRefs.getOrPut(itemId) { mutableSetOf() },
                    createdAtMs = row[DueItemsTable.createdAt].toEpochMilli(),
                    sourceFingerprint = row[DueItemsTable.sourceFingerprint]
                )
            }.toMutableList()

            val results = mutableListOf<CandidateUpsertResult>()

            for (input in inputs) {
                val candidate = input.candidate
                if (candidate == null) {
                    results.add(
                        CandidateUpsertResult(
                            gmailMessageId = input.gmailMessageId,
                            historyId = input.historyId,
                            internalDateMs = input.internalDateMs,
                            matchedDueItemId = null,
                            wasCreatedOrUpdated = false
                        )
                    )
                    continue
                }

                val incomingClubbable = ClubbablePayment(
                    title = candidate.title,
                    amount = candidate.amount,
                    currencySymbol = candidate.currencySymbol,
                    category = candidate.category,
                    dueDateMillis = candidate.dueDateMillis,
                    sourceSender = candidate.sourceSender,
                    referenceKeys = candidate.referenceKeys,
                    messageTimeMillis = candidate.messageTimeMillis
                )

                val matchedByClubbing = workingSet.firstOrNull { existing ->
                    PaymentDeduplicator.shouldClub(
                        a = ClubbablePayment(
                            title = existing.title,
                            amount = existing.amount,
                            currencySymbol = existing.currencySymbol,
                            category = existing.category,
                            dueDateMillis = existing.dueDateMs,
                            sourceSender = existing.sourceSender,
                            referenceKeys = existing.referenceKeys,
                            messageTimeMillis = existing.createdAtMs
                        ),
                        b = incomingClubbable,
                        timeZone = tz
                    )
                }

                val matchedExisting = matchedByClubbing ?: workingSet.firstOrNull {
                    it.sourceFingerprint == candidate.sourceFingerprint
                }

                if (matchedExisting != null) {
                    val betterTitle = PaymentDeduplicator.pickBetterTitle(matchedExisting.title, candidate.title)
                    val resolvedDueDate = matchedExisting.dueDateMs ?: candidate.dueDateMillis
                    matchedExisting.title = betterTitle.take(255)
                    matchedExisting.dueDateMs = resolvedDueDate
                    matchedExisting.mergedCount += 1
                    matchedExisting.badges.add(candidate.sourceType.badge)

                    val newlyAddedRefs = candidate.referenceKeys - matchedExisting.referenceKeys
                    matchedExisting.referenceKeys.addAll(newlyAddedRefs)

                    DueItemsTable.update({ DueItemsTable.id eq matchedExisting.id }) {
                        it[title] = matchedExisting.title
                        it[dueDateMs] = resolvedDueDate
                        it[mergedCount] = matchedExisting.mergedCount
                        it[sourceBadges] = matchedExisting.badges.joinToString(",")
                        it[updatedAt] = now
                    }

                    insertNewPaymentRefs(userId, matchedExisting.id, newlyAddedRefs, now)

                    results.add(
                        CandidateUpsertResult(
                            gmailMessageId = input.gmailMessageId,
                            historyId = input.historyId,
                            internalDateMs = input.internalDateMs,
                            matchedDueItemId = matchedExisting.id,
                            wasCreatedOrUpdated = true
                        )
                    )
                } else {
                    // Check if fingerprint belonged to a previously soft-deleted item; if so, skip resurrecting deleted items
                    val deletedItemId = allFingerprints[candidate.sourceFingerprint]
                    if (deletedItemId != null) {
                        results.add(
                            CandidateUpsertResult(
                                gmailMessageId = input.gmailMessageId,
                                historyId = input.historyId,
                                internalDateMs = input.internalDateMs,
                                matchedDueItemId = deletedItemId,
                                wasCreatedOrUpdated = false
                            )
                        )
                        continue
                    }

                    val newId = UUID.randomUUID()
                    val cleanTitle = candidate.title.trim().take(255)
                    val badges = mutableSetOf(candidate.sourceType.badge)
                    val truncatedSnippet = candidate.rawSnippet.trim().take(280)

                    DueItemsTable.insert {
                        it[id] = newId
                        it[DueItemsTable.userId] = userId
                        it[DueItemsTable.gmailAccountId] = gmailAccountId
                        it[title] = cleanTitle
                        it[amount] = candidate.amount.toMoneyDecimal()
                        it[currencySymbol] = candidate.currencySymbol.take(8)
                        it[category] = candidate.category.name
                        it[dueDateMs] = candidate.dueDateMillis
                        it[billingCycle] = candidate.billingCycle.name
                        it[sourceType] = candidate.sourceType.name
                        it[sourceSender] = candidate.sourceSender.take(255)
                        it[note] = truncatedSnippet
                        it[isPaidOrCompleted] = false
                        it[sourceFingerprint] = candidate.sourceFingerprint.take(128)
                        it[mergedCount] = 1
                        it[sourceBadges] = badges.joinToString(",")
                        it[createdAt] = now
                        it[updatedAt] = now
                        it[deletedAt] = null
                    }

                    insertNewPaymentRefs(userId, newId, candidate.referenceKeys, now)
                    allFingerprints[candidate.sourceFingerprint] = newId

                    workingSet.add(
                        MutableExistingItem(
                            id = newId,
                            title = cleanTitle,
                            amount = candidate.amount,
                            currencySymbol = candidate.currencySymbol,
                            category = candidate.category,
                            dueDateMs = candidate.dueDateMillis,
                            sourceSender = candidate.sourceSender,
                            mergedCount = 1,
                            badges = badges,
                            referenceKeys = candidate.referenceKeys.toMutableSet(),
                            createdAtMs = now.toEpochMilli(),
                            sourceFingerprint = candidate.sourceFingerprint
                        )
                    )

                    results.add(
                        CandidateUpsertResult(
                            gmailMessageId = input.gmailMessageId,
                            historyId = input.historyId,
                            internalDateMs = input.internalDateMs,
                            matchedDueItemId = newId,
                            wasCreatedOrUpdated = true
                        )
                    )
                }
            }

            return results
    }

    private fun insertNewPaymentRefs(
        userId: UUID,
        dueItemId: UUID,
        refs: Set<String>,
        now: Instant
    ) {
        if (refs.isEmpty()) return
        for (refKey in refs) {
            val cleanKey = refKey.trim().take(128)
            if (cleanKey.isBlank()) continue
            val refType = cleanKey.substringBefore(":", "OTHER").take(32)
            PaymentReferencesTable.insert {
                it[id] = UUID.randomUUID()
                it[PaymentReferencesTable.userId] = userId
                it[PaymentReferencesTable.dueItemId] = dueItemId
                it[PaymentReferencesTable.refKey] = cleanKey
                it[PaymentReferencesTable.refType] = refType
                it[createdAt] = now
            }
        }
    }

    private fun loadReferencesByItem(userId: UUID, itemIds: List<UUID>): Map<UUID, Set<String>> {
        if (itemIds.isEmpty()) return emptyMap()
        val grouped = mutableMapOf<UUID, MutableSet<String>>()
        PaymentReferencesTable
            .selectAll()
            .where {
                (PaymentReferencesTable.userId eq userId) and
                    (PaymentReferencesTable.dueItemId inList itemIds)
            }
            .forEach { row ->
                val itemId = row[PaymentReferencesTable.dueItemId]
                grouped.getOrPut(itemId) { linkedSetOf() }.add(row[PaymentReferencesTable.refKey])
            }
        return grouped
    }

    private fun parseBadges(raw: String): Set<String> {
        return raw.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSet()
    }

    private fun Double.toMoneyDecimal(): BigDecimal {
        return BigDecimal.valueOf(this).setScale(2, RoundingMode.HALF_UP)
    }

    private fun ResultRow.toRecord(refs: Set<String>): DueItemRecord {
        return DueItemRecord(
            id = this[DueItemsTable.id],
            userId = this[DueItemsTable.userId],
            gmailAccountId = this[DueItemsTable.gmailAccountId],
            title = this[DueItemsTable.title],
            amount = this[DueItemsTable.amount].toDouble(),
            currencySymbol = this[DueItemsTable.currencySymbol],
            category = runCatching { DueCategory.valueOf(this[DueItemsTable.category]) }
                .getOrDefault(DueCategory.BILL),
            dueDateMs = this[DueItemsTable.dueDateMs],
            billingCycle = runCatching { BillingCycle.valueOf(this[DueItemsTable.billingCycle]) }
                .getOrDefault(BillingCycle.ONE_TIME),
            sourceType = runCatching { SourceType.valueOf(this[DueItemsTable.sourceType]) }
                .getOrDefault(SourceType.GMAIL),
            sourceSender = this[DueItemsTable.sourceSender],
            note = this[DueItemsTable.note],
            isPaidOrCompleted = this[DueItemsTable.isPaidOrCompleted],
            sourceFingerprint = this[DueItemsTable.sourceFingerprint],
            mergedCount = this[DueItemsTable.mergedCount],
            sourceBadges = parseBadges(this[DueItemsTable.sourceBadges]),
            referenceKeys = refs,
            createdAt = this[DueItemsTable.createdAt],
            updatedAt = this[DueItemsTable.updatedAt],
            deletedAt = this[DueItemsTable.deletedAt]
        )
    }
}
