package com.duewise.engine.deduplication

import com.duewise.engine.dates.DueDateExtractor
import com.duewise.engine.fingerprints.ReferenceKeyExtractor
import com.duewise.engine.models.ClubbablePayment
import com.duewise.engine.normalization.MerchantNormalizer
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToLong

object PaymentDeduplicator {

    private const val DAY_MILLIS = DueDateExtractor.DAY_MILLIS

    fun extractReferenceKeys(text: String): Set<String> =
        ReferenceKeyExtractor.extractReferenceKeys(text)

    fun formatDisplayReferences(referenceKeys: Set<String>): String =
        ReferenceKeyExtractor.formatDisplayReferences(referenceKeys)

    fun parseSerializedKeys(serialized: String): Set<String> =
        ReferenceKeyExtractor.parseSerializedKeys(serialized)

    fun serializeKeys(keys: Set<String>): String =
        ReferenceKeyExtractor.serializeKeys(keys)

    fun extractSenderKeys(sender: String, title: String): Set<String> =
        MerchantNormalizer.extractSenderKeys(sender, title)

    fun shouldClub(
        a: ClubbablePayment,
        b: ClubbablePayment,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        val aTxRefs = a.referenceKeys.filter { it.startsWith("TX:") }.toSet()
        val bTxRefs = b.referenceKeys.filter { it.startsWith("TX:") }.toSet()
        val sharedTxRefs = aTxRefs intersect bTxRefs

        // 1. Repeated messages citing the exact same order, invoice, bill, tracking, or mandate reference ID
        if (sharedTxRefs.isNotEmpty()) {
            val dateA = a.dueDateMillis
            val dateB = b.dueDateMillis
            if (dateA == null || dateB == null || abs(dateA - dateB) <= 21 * DAY_MILLIS) {
                return true
            }
        }

        // If both explicitly carry distinct non-overlapping transaction/order/invoice IDs, keep them separate
        if (aTxRefs.isNotEmpty() && bTxRefs.isNotEmpty() && sharedTxRefs.isEmpty()) {
            return false
        }

        // 2. Same price value + same sender/merchant + same due date (or matching account ref / same-cycle reminder)
        val sameAmount = a.currencySymbol == b.currencySymbol &&
            (a.amount * 100.0).roundToLong() == (b.amount * 100.0).roundToLong()
        if (!sameAmount) return false

        val keysA = extractSenderKeys(a.sourceSender, a.title)
        val keysB = extractSenderKeys(b.sourceSender, b.title)
        val sameSender = MerchantNormalizer.sendersOverlap(keysA, keysB)
        if (!sameSender) return false

        val dateA = a.dueDateMillis
        val dateB = b.dueDateMillis
        if (dateA != null && dateB != null) {
            return isSameCalendarDay(dateA, dateB, timeZone)
        }

        val aAcctRefs = a.referenceKeys.filter { it.startsWith("ACCT:") }.toSet()
        val bAcctRefs = b.referenceKeys.filter { it.startsWith("ACCT:") }.toSet()
        if ((aAcctRefs intersect bAcctRefs).isNotEmpty()) {
            return abs(a.messageTimeMillis - b.messageTimeMillis) <= 14 * DAY_MILLIS
        }

        // One or both messages didn't include a parsed due date, but same price, sender, and category within 10 days
        return a.category == b.category &&
            abs(a.messageTimeMillis - b.messageTimeMillis) <= 10 * DAY_MILLIS
    }

    fun pickBetterTitle(existingTitle: String, incomingTitle: String): String {
        val cleanExisting = existingTitle.trim()
        val cleanIncoming = incomingTitle.trim()
        if (cleanExisting.isBlank()) return cleanIncoming
        if (cleanIncoming.isBlank()) return cleanExisting

        val genericTitles = setOf("Active Subscription", "Cash on Delivery Order", "Upcoming Payment")
        if (cleanExisting in genericTitles && cleanIncoming !in genericTitles) return cleanIncoming
        if (cleanIncoming in genericTitles && cleanExisting !in genericTitles) return cleanExisting

        return if (cleanIncoming.length > cleanExisting.length &&
            cleanIncoming.contains(cleanExisting, ignoreCase = true)
        ) {
            cleanIncoming
        } else {
            cleanExisting
        }
    }

    fun isSameCalendarDay(
        millisA: Long,
        millisB: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean = DueDateExtractor.isSameCalendarDay(millisA, millisB, timeZone)
}
