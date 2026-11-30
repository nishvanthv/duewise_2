package com.example.data.local

import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.data.model.ParsedTransactionCandidate
import com.example.data.model.SourceType
import com.example.data.remote.DueItemDto
import com.example.scanner.ClubbablePayment
import com.example.scanner.OnDeviceTransactionParser
import com.example.scanner.PaymentDeduplicator
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class CloudReconcileSummary(
    val upsertedCount: Int,
    val deletedCount: Int,
    val conflictCount: Int
)

class DueItemRepository(private val dueItemDao: DueItemDao) {
    val allItems: Flow<List<DueItemEntity>> = dueItemDao.observeAllItems()

    suspend fun insertParsedCandidates(candidates: List<ParsedTransactionCandidate>): Int {
        if (candidates.isEmpty()) return 0

        val existingItems = dueItemDao.getAllItemsOnce().toMutableList()
        val toUpdate = linkedMapOf<Long, DueItemEntity>()
        val toInsert = mutableListOf<DueItemEntity>()

        for (candidate in candidates) {
            val candidateKey = candidateMessageKey(candidate)
            val candidateClubbable = candidate.toClubbable()

            // 1. Check if this exact message fingerprint was already processed into an existing item
            val exactExistingIdx = existingItems.indexOfFirst { entity ->
                entity.sourceFingerprint == candidate.sourceFingerprint ||
                    candidateKey in PaymentDeduplicator.parseSerializedKeys(entity.seenMessageKeys)
            }
            if (exactExistingIdx >= 0) {
                val existing = existingItems[exactExistingIdx]
                val enriched = enrichIfNeeded(existing, candidate)
                if (enriched != existing) {
                    existingItems[exactExistingIdx] = enriched
                    if (enriched.id > 0L) {
                        toUpdate[enriched.id] = enriched
                    } else {
                        replaceInPendingInserts(toInsert, enriched)
                    }
                }
                continue
            }

            // 2. Check if this candidate represents a repeated message for an already tracked payment
            val matchIdx = existingItems.indexOfFirst { existing ->
                PaymentDeduplicator.shouldClub(existing.toClubbable(), candidateClubbable)
            }

            if (matchIdx >= 0) {
                val existing = existingItems[matchIdx]
                val merged = mergeEntityWithCandidate(existing, candidate, candidateKey)
                existingItems[matchIdx] = merged
                if (merged.id > 0L) {
                    toUpdate[merged.id] = merged
                } else {
                    replaceInPendingInserts(toInsert, merged)
                }
            } else {
                val initialRefs = PaymentDeduplicator.serializeKeys(candidate.referenceKeys)
                val newEntity = DueItemEntity(
                    title = candidate.title,
                    amount = candidate.amount,
                    currencySymbol = candidate.currencySymbol,
                    category = candidate.category,
                    dueDateMillis = candidate.dueDateMillis,
                    billingCycle = candidate.billingCycle,
                    sourceType = candidate.sourceType,
                    sourceSender = candidate.sourceSender,
                    rawSnippet = candidate.rawSnippet,
                    isPaidOrCompleted = false,
                    sourceFingerprint = candidate.sourceFingerprint,
                    createdAtMillis = candidate.messageTimeMillis,
                    referenceKeys = initialRefs,
                    mergedCount = 1,
                    sourceBadges = candidate.sourceType.badge,
                    seenMessageKeys = candidateKey,
                    syncState = SyncState.LOCAL_ONLY
                )
                existingItems.add(newEntity)
                toInsert.add(newEntity)
            }
        }

        toUpdate.values.forEach { dueItemDao.updateItem(it) }

        return if (toInsert.isNotEmpty()) {
            val results = dueItemDao.insertAllIgnoreDuplicates(toInsert)
            results.count { it != -1L }
        } else {
            0
        }
    }

    suspend fun reconcileCloudItems(
        cloudItems: List<DueItemDto>,
        syncedAtMillis: Long = System.currentTimeMillis()
    ): CloudReconcileSummary {
        if (cloudItems.isEmpty()) return CloudReconcileSummary(0, 0, 0)

        val allExisting = dueItemDao.getAllItemsIncludingDeletedOnce().toMutableList()
        var upsertedCount = 0
        var deletedCount = 0
        var conflictCount = 0

        for (dto in cloudItems) {
            val cloudUpdatedMs = parseIsoTimestampMillis(dto.updatedAt) ?: syncedAtMillis
            val cloudCreatedMs = parseIsoTimestampMillis(dto.createdAt) ?: syncedAtMillis
            val isCloudDeleted = !dto.deletedAt.isNullOrBlank()

            val byCloudIdIdx = allExisting.indexOfFirst { it.cloudId == dto.id }
            if (isCloudDeleted) {
                if (byCloudIdIdx >= 0) {
                    val existing = allExisting[byCloudIdIdx]
                    if (existing.syncState == SyncState.PENDING_UPDATE) {
                        val conflicted = existing.copy(
                            syncState = SyncState.CONFLICT,
                            cloudUpdatedAtMillis = cloudUpdatedMs,
                            lastSyncedAtMillis = syncedAtMillis,
                            conflictNote = "Updated offline after being deleted in cloud"
                        )
                        dueItemDao.updateItem(conflicted)
                        allExisting[byCloudIdIdx] = conflicted
                        conflictCount++
                    } else {
                        dueItemDao.deleteById(existing.id)
                        allExisting.removeAt(byCloudIdIdx)
                        deletedCount++
                    }
                }
                continue
            }

            val parsedCategory = runCatching { DueCategory.valueOf(dto.category) }.getOrDefault(DueCategory.BILL)
            val parsedCycle = runCatching { BillingCycle.valueOf(dto.billingCycle) }.getOrDefault(BillingCycle.ONE_TIME)
            val parsedSource = runCatching { SourceType.valueOf(dto.sourceType) }.getOrDefault(SourceType.GMAIL)
            val dtoRefs = dto.referenceKeys.map { it.trim() }.filter { it.isNotBlank() }.toSet()
            val dtoBadges = dto.sourceBadges.map { it.trim() }.filter { it.isNotBlank() }.ifEmpty { listOf(parsedSource.badge) }

            if (byCloudIdIdx >= 0) {
                val existing = allExisting[byCloudIdIdx]
                if (existing.syncState == SyncState.PENDING_DELETE || existing.isDeletedLocally) {
                    continue
                }
                if (existing.syncState == SyncState.PENDING_UPDATE) {
                    val lastSynced = existing.lastSyncedAtMillis ?: 0L
                    if (cloudUpdatedMs > lastSynced && conflictCount >= 0) {
                        val flagged = existing.copy(
                            cloudUpdatedAtMillis = cloudUpdatedMs,
                            conflictNote = "Cloud version changed while offline; local edit queued"
                        )
                        dueItemDao.updateItem(flagged)
                        allExisting[byCloudIdIdx] = flagged
                    }
                    continue
                }

                val mergedBadges = mergeBadges(
                    existing.sourceBadges.ifBlank { existing.sourceType.badge },
                    dtoBadges.joinToString(", ")
                )
                val mergedRefs = PaymentDeduplicator.serializeKeys(
                    resolveReferenceKeys(existing) + dtoRefs
                )
                val updated = existing.copy(
                    gmailAccountId = dto.gmailAccountId ?: existing.gmailAccountId,
                    title = dto.title,
                    amount = dto.amount,
                    currencySymbol = dto.currencySymbol,
                    category = parsedCategory,
                    dueDateMillis = dto.dueDateMs,
                    billingCycle = parsedCycle,
                    sourceSender = dto.sourceSender.ifBlank { existing.sourceSender },
                    rawSnippet = dto.note.ifBlank { existing.rawSnippet },
                    note = if (existing.syncState == SyncState.LOCAL_ONLY) existing.note else dto.note,
                    isPaidOrCompleted = dto.isPaidOrCompleted,
                    mergedCount = maxOf(existing.mergedCount, dto.mergedCount),
                    sourceBadges = mergedBadges,
                    referenceKeys = mergedRefs,
                    cloudUpdatedAtMillis = cloudUpdatedMs,
                    lastSyncedAtMillis = syncedAtMillis,
                    syncState = SyncState.SYNCED,
                    isDeletedLocally = false,
                    conflictNote = null
                )
                dueItemDao.updateItem(updated)
                allExisting[byCloudIdIdx] = updated
                upsertedCount++
                continue
            }

            // Not matched by cloudId yet — check fingerprint or cross-source deduplication (SMS/Notif vs Cloud Gmail)
            val byFingerprintIdx = allExisting.indexOfFirst { it.sourceFingerprint == dto.sourceFingerprint }
            val dtoClubbable = ClubbablePayment(
                title = dto.title,
                amount = dto.amount,
                currencySymbol = dto.currencySymbol,
                category = parsedCategory,
                dueDateMillis = dto.dueDateMs,
                sourceSender = dto.sourceSender,
                referenceKeys = dtoRefs,
                messageTimeMillis = cloudCreatedMs
            )
            val matchIdx = if (byFingerprintIdx >= 0) {
                byFingerprintIdx
            } else {
                allExisting.indexOfFirst { existing ->
                    !existing.isDeletedLocally &&
                        PaymentDeduplicator.shouldClub(existing.toClubbable(), dtoClubbable)
                }
            }

            if (matchIdx >= 0) {
                val existing = allExisting[matchIdx]
                if (existing.isDeletedLocally) continue
                val unionRefs = resolveReferenceKeys(existing) + dtoRefs
                val badges = mergeBadges(
                    existing.sourceBadges.ifBlank { existing.sourceType.badge },
                    dtoBadges.joinToString(", ")
                )
                val merged = existing.copy(
                    cloudId = dto.id,
                    gmailAccountId = dto.gmailAccountId ?: existing.gmailAccountId,
                    title = PaymentDeduplicator.pickBetterTitle(existing.title, dto.title),
                    dueDateMillis = existing.dueDateMillis ?: dto.dueDateMs,
                    isPaidOrCompleted = existing.isPaidOrCompleted || dto.isPaidOrCompleted,
                    mergedCount = maxOf(existing.mergedCount, dto.mergedCount) +
                        if (existing.cloudId == null && byFingerprintIdx < 0) 1 else 0,
                    sourceBadges = badges,
                    referenceKeys = PaymentDeduplicator.serializeKeys(unionRefs),
                    rawSnippet = existing.rawSnippet.ifBlank { dto.note },
                    cloudUpdatedAtMillis = cloudUpdatedMs,
                    lastSyncedAtMillis = syncedAtMillis,
                    syncState = if (existing.syncState == SyncState.PENDING_UPDATE) SyncState.PENDING_UPDATE else SyncState.SYNCED,
                    conflictNote = null
                )
                dueItemDao.updateItem(merged)
                allExisting[matchIdx] = merged
                upsertedCount++
            } else {
                val entity = DueItemEntity(
                    title = dto.title,
                    amount = dto.amount,
                    currencySymbol = dto.currencySymbol,
                    category = parsedCategory,
                    dueDateMillis = dto.dueDateMs,
                    billingCycle = parsedCycle,
                    sourceType = parsedSource,
                    sourceSender = dto.sourceSender,
                    rawSnippet = dto.note,
                    note = "",
                    isPaidOrCompleted = dto.isPaidOrCompleted,
                    sourceFingerprint = dto.sourceFingerprint,
                    createdAtMillis = cloudCreatedMs,
                    referenceKeys = PaymentDeduplicator.serializeKeys(dtoRefs),
                    mergedCount = dto.mergedCount.coerceAtLeast(1),
                    sourceBadges = dtoBadges.joinToString(", "),
                    seenMessageKeys = "",
                    cloudId = dto.id,
                    gmailAccountId = dto.gmailAccountId,
                    cloudUpdatedAtMillis = cloudUpdatedMs,
                    lastSyncedAtMillis = syncedAtMillis,
                    syncState = SyncState.SYNCED,
                    isDeletedLocally = false
                )
                val newId = dueItemDao.insertOrReplace(entity)
                allExisting.add(entity.copy(id = newId))
                upsertedCount++
            }
        }

        return CloudReconcileSummary(
            upsertedCount = upsertedCount,
            deletedCount = deletedCount,
            conflictCount = conflictCount
        )
    }

    suspend fun getPendingSyncItems(): List<DueItemEntity> = dueItemDao.getPendingSyncItems()

    suspend fun markSynced(entity: DueItemEntity, cloudUpdatedAtMillis: Long?, syncedAtMillis: Long) {
        dueItemDao.updateItem(
            entity.copy(
                syncState = SyncState.SYNCED,
                cloudUpdatedAtMillis = cloudUpdatedAtMillis ?: entity.cloudUpdatedAtMillis,
                lastSyncedAtMillis = syncedAtMillis,
                conflictNote = null
            )
        )
    }

    suspend fun removePendingDeleteRow(id: Long) {
        dueItemDao.deleteById(id)
    }

    suspend fun deleteCloudBackedItems() {
        dueItemDao.deleteCloudBackedItems()
    }

    suspend fun deleteItemsForGmailAccount(gmailAccountId: String) {
        dueItemDao.deleteByGmailAccountId(gmailAccountId)
    }

    suspend fun pruneInvalidScannedItems(defaultCurrency: String): Int {
        val scanned = dueItemDao.getScannedItemsOnce()
        val invalidIds = mutableListOf<Long>()

        for (item in scanned) {
            // Cloud-synced items are validated server-side; only prune local SMS/Notification items
            if (item.cloudId != null || item.rawSnippet.isBlank()) continue
            val reparsed = OnDeviceTransactionParser.parse(
                rawText = item.rawSnippet,
                sender = item.sourceSender,
                sourceType = item.sourceType,
                referenceTimeMillis = item.createdAtMillis,
                defaultCurrency = defaultCurrency
            )
            if (reparsed == null) {
                val looksTruncated = item.rawSnippet.length >= 250
                if (!looksTruncated && item.sourceType != SourceType.SHARE) {
                    invalidIds.add(item.id)
                }
            } else {
                val combinedRefs = PaymentDeduplicator.parseSerializedKeys(item.referenceKeys) +
                    reparsed.referenceKeys
                val serializedRefs = PaymentDeduplicator.serializeKeys(combinedRefs)
                if (reparsed.amount != item.amount ||
                    reparsed.currencySymbol != item.currencySymbol ||
                    serializedRefs != item.referenceKeys
                ) {
                    dueItemDao.insertOrReplace(
                        item.copy(
                            amount = reparsed.amount,
                            currencySymbol = reparsed.currencySymbol,
                            title = PaymentDeduplicator.pickBetterTitle(item.title, reparsed.title),
                            referenceKeys = serializedRefs,
                            sourceBadges = item.sourceBadges.ifBlank { item.sourceType.badge }
                        )
                    )
                }
            }
        }

        if (invalidIds.isNotEmpty()) {
            dueItemDao.deleteByIds(invalidIds)
        }

        val consolidated = consolidateDuplicateItems()
        return invalidIds.size + consolidated
    }

    suspend fun consolidateDuplicateItems(): Int {
        val all = dueItemDao.getAllItemsOnce()
            .sortedBy { it.createdAtMillis }
        if (all.size < 2) return 0

        val kept = mutableListOf<DueItemEntity>()
        val idsToDelete = mutableListOf<Long>()
        val updated = linkedMapOf<Long, DueItemEntity>()

        for (item in all) {
            val itemRefs = resolveReferenceKeys(item)
            val normalizedItem = if (itemRefs != PaymentDeduplicator.parseSerializedKeys(item.referenceKeys)) {
                item.copy(referenceKeys = PaymentDeduplicator.serializeKeys(itemRefs))
            } else {
                item
            }

            val matchIdx = kept.indexOfFirst { existing ->
                PaymentDeduplicator.shouldClub(existing.toClubbable(), normalizedItem.toClubbable())
            }

            if (matchIdx >= 0) {
                val existing = kept[matchIdx]
                // Avoid deleting a cloud-backed item if the other is purely local; keep cloudId!
                val merged = mergeTwoEntities(existing, normalizedItem)
                kept[matchIdx] = merged
                updated[merged.id] = merged
                idsToDelete.add(normalizedItem.id)
            } else {
                kept.add(normalizedItem)
                if (normalizedItem != item) {
                    updated[normalizedItem.id] = normalizedItem
                }
            }
        }

        updated.values.forEach { dueItemDao.updateItem(it) }
        if (idsToDelete.isNotEmpty()) {
            dueItemDao.deleteByIds(idsToDelete)
        }
        return idsToDelete.size
    }

    suspend fun saveManualOrEditedItem(item: DueItemEntity): DueItemEntity {
        val tagged = if (item.cloudId != null) {
            item.copy(syncState = SyncState.PENDING_UPDATE, isDeletedLocally = false)
        } else {
            item
        }
        val rowId = dueItemDao.insertOrReplace(tagged)
        return if (tagged.id == 0L) tagged.copy(id = rowId) else tagged
    }

    suspend fun toggleCompleted(id: Long, completed: Boolean) {
        dueItemDao.setCompleted(id, completed)
    }

    suspend fun toggleCompletedWithSync(item: DueItemEntity, completed: Boolean): DueItemEntity {
        val updated = if (item.cloudId != null) {
            item.copy(
                isPaidOrCompleted = completed,
                syncState = SyncState.PENDING_UPDATE
            )
        } else {
            item.copy(isPaidOrCompleted = completed)
        }
        dueItemDao.updateItem(updated)
        return updated
    }

    suspend fun deleteById(id: Long) {
        dueItemDao.deleteById(id)
    }

    suspend fun deleteWithSync(item: DueItemEntity): DueItemEntity? {
        return if (item.cloudId != null) {
            val tombstoned = item.copy(
                isDeletedLocally = true,
                syncState = SyncState.PENDING_DELETE
            )
            dueItemDao.updateItem(tombstoned)
            tombstoned
        } else {
            dueItemDao.deleteById(item.id)
            null
        }
    }

    suspend fun restoreUndoneItem(item: DueItemEntity): DueItemEntity {
        val restored = item.copy(
            isDeletedLocally = false,
            syncState = if (item.cloudId != null) SyncState.PENDING_UPDATE else SyncState.LOCAL_ONLY
        )
        val rowId = dueItemDao.insertOrReplace(restored)
        return if (restored.id == 0L) restored.copy(id = rowId) else restored
    }

    private fun candidateMessageKey(candidate: ParsedTransactionCandidate): String {
        return "${candidate.sourceFingerprint}:${candidate.sourceType.name}:${candidate.messageTimeMillis}"
    }

    private fun ParsedTransactionCandidate.toClubbable(): ClubbablePayment {
        return ClubbablePayment(
            title = title,
            amount = amount,
            currencySymbol = currencySymbol,
            category = category,
            dueDateMillis = dueDateMillis,
            sourceSender = sourceSender,
            referenceKeys = referenceKeys,
            messageTimeMillis = messageTimeMillis
        )
    }

    private fun DueItemEntity.toClubbable(): ClubbablePayment {
        return ClubbablePayment(
            title = title,
            amount = amount,
            currencySymbol = currencySymbol,
            category = category,
            dueDateMillis = dueDateMillis,
            sourceSender = sourceSender,
            referenceKeys = resolveReferenceKeys(this),
            messageTimeMillis = createdAtMillis
        )
    }

    private fun resolveReferenceKeys(entity: DueItemEntity): Set<String> {
        val stored = PaymentDeduplicator.parseSerializedKeys(entity.referenceKeys)
        if (stored.isNotEmpty() || entity.rawSnippet.isBlank()) return stored
        return PaymentDeduplicator.extractReferenceKeys(entity.rawSnippet)
    }

    private fun enrichIfNeeded(existing: DueItemEntity, candidate: ParsedTransactionCandidate): DueItemEntity {
        val unionRefs = resolveReferenceKeys(existing) + candidate.referenceKeys
        val serializedRefs = PaymentDeduplicator.serializeKeys(unionRefs)
        val badges = mergeBadges(existing.sourceBadges.ifBlank { existing.sourceType.badge }, candidate.sourceType.badge)
        val seen = PaymentDeduplicator.parseSerializedKeys(existing.seenMessageKeys) + candidateMessageKey(candidate)
        return if (serializedRefs != existing.referenceKeys || badges != existing.sourceBadges) {
            existing.copy(
                referenceKeys = serializedRefs,
                sourceBadges = badges,
                seenMessageKeys = PaymentDeduplicator.serializeKeys(seen.take(25).toSet()),
                dueDateMillis = existing.dueDateMillis ?: candidate.dueDateMillis
            )
        } else {
            existing
        }
    }

    private fun mergeEntityWithCandidate(
        existing: DueItemEntity,
        candidate: ParsedTransactionCandidate,
        candidateKey: String
    ): DueItemEntity {
        val unionRefs = resolveReferenceKeys(existing) + candidate.referenceKeys
        val seenKeys = PaymentDeduplicator.parseSerializedKeys(existing.seenMessageKeys) +
            existing.sourceFingerprint +
            candidateKey
        val badges = mergeBadges(existing.sourceBadges.ifBlank { existing.sourceType.badge }, candidate.sourceType.badge)
        val betterTitle = PaymentDeduplicator.pickBetterTitle(existing.title, candidate.title)

        val sharedTx = resolveReferenceKeys(existing).any { it.startsWith("TX:") && it in candidate.referenceKeys }
        val updatedDueDate = when {
            existing.dueDateMillis == null -> candidate.dueDateMillis
            sharedTx && candidate.dueDateMillis != null && candidate.messageTimeMillis >= existing.createdAtMillis ->
                candidate.dueDateMillis
            else -> existing.dueDateMillis
        }

        val updatedSnippet = if (candidate.messageTimeMillis >= existing.createdAtMillis &&
            candidate.rawSnippet.length >= 24
        ) {
            candidate.rawSnippet
        } else {
            existing.rawSnippet
        }

        val updatedSender = existing.sourceSender.ifBlank { candidate.sourceSender }

        return existing.copy(
            title = betterTitle,
            dueDateMillis = updatedDueDate,
            sourceSender = updatedSender,
            rawSnippet = updatedSnippet,
            referenceKeys = PaymentDeduplicator.serializeKeys(unionRefs),
            mergedCount = existing.mergedCount + 1,
            sourceBadges = badges,
            seenMessageKeys = PaymentDeduplicator.serializeKeys(seenKeys.toList().takeLast(25).toSet()),
            createdAtMillis = maxOf(existing.createdAtMillis, candidate.messageTimeMillis)
        )
    }

    private fun mergeTwoEntities(primary: DueItemEntity, duplicate: DueItemEntity): DueItemEntity {
        val unionRefs = resolveReferenceKeys(primary) + resolveReferenceKeys(duplicate)
        val seenKeys = PaymentDeduplicator.parseSerializedKeys(primary.seenMessageKeys) +
            PaymentDeduplicator.parseSerializedKeys(duplicate.seenMessageKeys) +
            primary.sourceFingerprint +
            duplicate.sourceFingerprint
        val badges = mergeBadges(
            primary.sourceBadges.ifBlank { primary.sourceType.badge },
            duplicate.sourceBadges.ifBlank { duplicate.sourceType.badge }
        )

        return primary.copy(
            cloudId = primary.cloudId ?: duplicate.cloudId,
            gmailAccountId = primary.gmailAccountId ?: duplicate.gmailAccountId,
            cloudUpdatedAtMillis = primary.cloudUpdatedAtMillis ?: duplicate.cloudUpdatedAtMillis,
            lastSyncedAtMillis = primary.lastSyncedAtMillis ?: duplicate.lastSyncedAtMillis,
            syncState = if (primary.cloudId != null || duplicate.cloudId != null) {
                if (primary.syncState == SyncState.PENDING_UPDATE || duplicate.syncState == SyncState.PENDING_UPDATE) {
                    SyncState.PENDING_UPDATE
                } else {
                    SyncState.SYNCED
                }
            } else {
                primary.syncState
            },
            title = PaymentDeduplicator.pickBetterTitle(primary.title, duplicate.title),
            dueDateMillis = primary.dueDateMillis ?: duplicate.dueDateMillis,
            sourceSender = primary.sourceSender.ifBlank { duplicate.sourceSender },
            rawSnippet = if (duplicate.createdAtMillis >= primary.createdAtMillis && duplicate.rawSnippet.isNotBlank()) {
                duplicate.rawSnippet
            } else {
                primary.rawSnippet
            },
            isPaidOrCompleted = primary.isPaidOrCompleted || duplicate.isPaidOrCompleted,
            referenceKeys = PaymentDeduplicator.serializeKeys(unionRefs),
            mergedCount = primary.mergedCount + duplicate.mergedCount.coerceAtLeast(1),
            sourceBadges = badges,
            seenMessageKeys = PaymentDeduplicator.serializeKeys(seenKeys.toList().takeLast(25).toSet()),
            createdAtMillis = maxOf(primary.createdAtMillis, duplicate.createdAtMillis)
        )
    }

    private fun mergeBadges(existingBadges: String, incomingBadge: String): String {
        val list = (existingBadges.split(",") + incomingBadge.split(","))
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        return list.joinToString(", ")
    }

    private fun replaceInPendingInserts(pending: MutableList<DueItemEntity>, updated: DueItemEntity) {
        val idx = pending.indexOfFirst { it.sourceFingerprint == updated.sourceFingerprint }
        if (idx >= 0) {
            pending[idx] = updated
        }
    }

    companion object {
        fun parseIsoTimestampMillis(raw: String?): Long? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            val normalized = trimmed
                .replace(Regex("""\.\d+(?=(Z|[+-]\d{2}:\d{2})$)"""), "")
                .replace("Z", "+0000")
                .replace(Regex("""([+-]\d{2}):(\d{2})$"""), "$1$2")
            val patterns = listOf("yyyy-MM-dd'T'HH:mm:ssZ", "yyyy-MM-dd'T'HH:mm:ss")
            for (pattern in patterns) {
                val parsed = runCatching {
                    SimpleDateFormat(pattern, Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                        isLenient = false
                    }.parse(normalized)?.time
                }.getOrNull()
                if (parsed != null) return parsed
            }
            return null
        }
    }
}
