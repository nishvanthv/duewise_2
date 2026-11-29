package com.example.data.local

import com.example.data.model.ParsedTransactionCandidate
import com.example.data.model.SourceType
import com.example.scanner.ClubbablePayment
import com.example.scanner.OnDeviceTransactionParser
import com.example.scanner.PaymentDeduplicator
import kotlinx.coroutines.flow.Flow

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
                    seenMessageKeys = candidateKey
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

    suspend fun pruneInvalidScannedItems(defaultCurrency: String): Int {
        val scanned = dueItemDao.getScannedItemsOnce()
        val invalidIds = mutableListOf<Long>()

        for (item in scanned) {
            if (item.rawSnippet.isBlank()) continue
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

    suspend fun saveManualOrEditedItem(item: DueItemEntity): Long {
        return dueItemDao.insertOrReplace(item)
    }

    suspend fun toggleCompleted(id: Long, completed: Boolean) {
        dueItemDao.setCompleted(id, completed)
    }

    suspend fun deleteById(id: Long) {
        dueItemDao.deleteById(id)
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
}
