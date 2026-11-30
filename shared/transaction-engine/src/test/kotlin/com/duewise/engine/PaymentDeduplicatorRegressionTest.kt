package com.duewise.engine

import com.duewise.engine.deduplication.PaymentDeduplicator
import com.duewise.engine.models.ClubbablePayment
import com.duewise.engine.models.DueCategory
import com.duewise.engine.models.ParsedTransactionCandidate
import com.duewise.engine.models.SourceType
import com.duewise.engine.parser.OnDeviceTransactionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class PaymentDeduplicatorRegressionTest {

    private val ist = TimeZone.getTimeZone("Asia/Kolkata")

    private fun dateAt(year: Int, month: Int, day: Int, hour: Int = 10): Long {
        return Calendar.getInstance(ist).apply {
            set(year, month, day, hour, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun ParsedTransactionCandidate.toClubbable() = ClubbablePayment(
        title = title,
        amount = amount,
        currencySymbol = currencySymbol,
        category = category,
        dueDateMillis = dueDateMillis,
        sourceSender = sourceSender,
        referenceKeys = referenceKeys,
        messageTimeMillis = messageTimeMillis
    )

    @Test
    fun clubsRepeatedMessagesSharingOrderOrReferenceIdAcrossGmailAndSms() {
        val day1 = dateAt(2026, Calendar.NOVEMBER, 26)
        val day3 = dateAt(2026, Calendar.NOVEMBER, 28)

        val emailOrder = OnDeviceTransactionParser.parse(
            rawText = "Your Amazon Order ID: #402-9918273 is confirmed. Cash on Delivery amount: ₹1,299.00. Arriving in 3 days.",
            sender = "order-update@amazon.in · user@gmail.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = day1,
            timeZone = ist
        )!!
        val smsOutForDelivery = OnDeviceTransactionParser.parse(
            rawText = "Out for delivery today: Amazon order #402-9918273. Please keep ₹1,299.00 ready for COD.",
            sender = "VM-AMAZON-S",
            sourceType = SourceType.SMS,
            referenceTimeMillis = day3,
            timeZone = ist
        )!!

        assertTrue(emailOrder.referenceKeys.contains("TX:4029918273"))
        assertTrue(smsOutForDelivery.referenceKeys.contains("TX:4029918273"))
        assertTrue(
            PaymentDeduplicator.shouldClub(
                emailOrder.toClubbable(),
                smsOutForDelivery.toClubbable(),
                timeZone = ist
            )
        )
    }

    @Test
    fun clubsSameObligationAcrossTwoLinkedGmailAccountsAndDetectsDuplicateReminders() {
        val personal = OnDeviceTransactionParser.parse(
            rawText = "HDFC Credit Card statement generated for card ending 4421. Total Amount Due: ₹18,450.50. Due Date: 05 Dec 2026.",
            sender = "alerts@hdfcbank.net · personal@gmail.com",
            sourceType = SourceType.GMAIL,
            externalMessageId = "personal_msg_1",
            timeZone = ist
        )!!
        val work = OnDeviceTransactionParser.parse(
            rawText = "Reminder: HDFC Bank Total Amt Due is Rs 18,450.50 for card XX4421. Pay by 05-Dec-2026.",
            sender = "statements@hdfcbank.com · work@gmail.com",
            sourceType = SourceType.GMAIL,
            externalMessageId = "work_msg_9",
            timeZone = ist
        )!!

        assertTrue(personal.referenceKeys.contains("ACCT:4421"))
        assertTrue(work.referenceKeys.contains("ACCT:4421"))
        assertTrue(PaymentDeduplicator.shouldClub(personal.toClubbable(), work.toClubbable(), ist))
        assertEquals("HDFC Credit Card", PaymentDeduplicator.pickBetterTitle("Upcoming Payment", personal.title))
        assertEquals("HDFC Credit Card", PaymentDeduplicator.pickBetterTitle("HDFC", personal.title))
    }

    @Test
    fun enforces21DayTxWindowAnd14DayAccountWindowAnd10DayNoDateWindow() {
        val nov1 = dateAt(2026, Calendar.NOVEMBER, 1)
        val nov20 = dateAt(2026, Calendar.NOVEMBER, 20)
        val nov25 = dateAt(2026, Calendar.NOVEMBER, 25)

        val tx1 = ClubbablePayment(
            title = "Airtel",
            amount = 599.0,
            currencySymbol = "₹",
            category = DueCategory.BILL,
            dueDateMillis = nov1,
            sourceSender = "ebill@airtel.com",
            referenceKeys = setOf("TX:INV998811"),
            messageTimeMillis = nov1
        )
        val txWithin21 = tx1.copy(dueDateMillis = nov20, messageTimeMillis = nov20)
        val txBeyond21 = tx1.copy(dueDateMillis = nov25, messageTimeMillis = nov25)

        assertTrue(PaymentDeduplicator.shouldClub(tx1, txWithin21, ist))
        assertFalse(PaymentDeduplicator.shouldClub(tx1, txBeyond21, ist))

        val acct1 = ClubbablePayment(
            title = "HDFC Bank",
            amount = 18450.50,
            currencySymbol = "₹",
            category = DueCategory.BILL,
            dueDateMillis = null,
            sourceSender = "AX-HDFCBK-S",
            referenceKeys = setOf("ACCT:4421"),
            messageTimeMillis = nov1
        )
        val acctWithin14 = acct1.copy(messageTimeMillis = dateAt(2026, Calendar.NOVEMBER, 14))
        val acctBeyond14 = acct1.copy(messageTimeMillis = nov20)

        assertTrue(PaymentDeduplicator.shouldClub(acct1, acctWithin14, ist))
        assertFalse(PaymentDeduplicator.shouldClub(acct1, acctBeyond14, ist))

        val noRef1 = acct1.copy(referenceKeys = emptySet())
        val noRefWithin10 = noRef1.copy(messageTimeMillis = dateAt(2026, Calendar.NOVEMBER, 10))
        val noRefBeyond10 = noRef1.copy(messageTimeMillis = dateAt(2026, Calendar.NOVEMBER, 14))
        val noRefDifferentCat = noRefWithin10.copy(category = DueCategory.SUBSCRIPTION)

        assertTrue(PaymentDeduplicator.shouldClub(noRef1, noRefWithin10, ist))
        assertFalse(PaymentDeduplicator.shouldClub(noRef1, noRefBeyond10, ist))
        assertFalse(PaymentDeduplicator.shouldClub(noRef1, noRefDifferentCat, ist))
    }

    @Test
    fun keepsDistinctTxRefsSeparateEvenOnSameSenderPriceAndDay() {
        val orderOne = OnDeviceTransactionParser.parse(
            rawText = "Out for delivery today: Amazon order #402-1111111. Please keep ₹499.00 ready for COD.",
            sender = "VM-AMAZON-S",
            sourceType = SourceType.SMS
        )!!
        val orderTwo = OnDeviceTransactionParser.parse(
            rawText = "Out for delivery today: Amazon order #402-2222222. Please keep ₹499.00 ready for COD.",
            sender = "VM-AMAZON-S",
            sourceType = SourceType.SMS
        )!!

        assertFalse(PaymentDeduplicator.shouldClub(orderOne.toClubbable(), orderTwo.toClubbable(), ist))
    }

    @Test
    fun handlesReferenceFormattingSerializationAndYearFilter() {
        val refs = PaymentDeduplicator.extractReferenceKeys(
            "Bill #2026 Invoice #INV-998812 for Card ending 4421 dated 12/12/2026"
        )
        assertTrue(refs.contains("TX:INV998812"))
        assertTrue(refs.contains("ACCT:4421"))
        assertFalse(refs.contains("TX:2026"))

        val serialized = PaymentDeduplicator.serializeKeys(refs)
        assertEquals(refs, PaymentDeduplicator.parseSerializedKeys(serialized))
        assertEquals("INV998812 · ••••4421", PaymentDeduplicator.formatDisplayReferences(refs))

        assertEquals(
            "Spotify Duo",
            PaymentDeduplicator.pickBetterTitle("Active Subscription", "Spotify Duo")
        )
        assertEquals(
            "HDFC Credit Card",
            PaymentDeduplicator.pickBetterTitle("HDFC", "HDFC Credit Card")
        )
    }
}
