package com.example.scanner

import java.util.TimeZone

typealias ClubbablePayment = com.duewise.engine.models.ClubbablePayment

/**
 * Android facade delegating payment deduplication and reference matching
 * to the shared Kotlin/JVM :shared:transaction-engine module.
 */
object PaymentDeduplicator {

    fun extractReferenceKeys(text: String): Set<String> =
        com.duewise.engine.deduplication.PaymentDeduplicator.extractReferenceKeys(text)

    fun formatDisplayReferences(referenceKeys: Set<String>): String =
        com.duewise.engine.deduplication.PaymentDeduplicator.formatDisplayReferences(referenceKeys)

    fun parseSerializedKeys(serialized: String): Set<String> =
        com.duewise.engine.deduplication.PaymentDeduplicator.parseSerializedKeys(serialized)

    fun serializeKeys(keys: Set<String>): String =
        com.duewise.engine.deduplication.PaymentDeduplicator.serializeKeys(keys)

    fun extractSenderKeys(sender: String, title: String): Set<String> =
        com.duewise.engine.deduplication.PaymentDeduplicator.extractSenderKeys(sender, title)

    fun shouldClub(
        a: ClubbablePayment,
        b: ClubbablePayment,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean = com.duewise.engine.deduplication.PaymentDeduplicator.shouldClub(a, b, timeZone)

    fun pickBetterTitle(existingTitle: String, incomingTitle: String): String =
        com.duewise.engine.deduplication.PaymentDeduplicator.pickBetterTitle(existingTitle, incomingTitle)

    fun isSameCalendarDay(
        millisA: Long,
        millisB: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean = com.duewise.engine.deduplication.PaymentDeduplicator.isSameCalendarDay(millisA, millisB, timeZone)
}
