package com.example

import com.example.data.model.DueCategory
import com.example.data.model.SourceType
import com.example.scanner.ClubbablePayment
import com.example.scanner.OnDeviceTransactionParser
import com.example.scanner.PaymentDeduplicator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PaymentDeduplicatorTest {

    @Test
    fun clubsRepeatedMessagesSharingOrderOrReferenceIdAcrossDifferentDates() {
        val day1 = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 26, 10, 0, 0) }.timeInMillis
        val day3 = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 28, 9, 0, 0) }.timeInMillis

        val emailOrder = OnDeviceTransactionParser.parse(
            rawText = "Your Amazon Order ID: #402-9918273 is confirmed. Cash on Delivery amount: ₹1,299.00. Arriving in 3 days.",
            sender = "order-update@amazon.in · user@gmail.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = day1
        )
        val smsOutForDelivery = OnDeviceTransactionParser.parse(
            rawText = "Out for delivery today: Amazon order #402-9918273. Please keep ₹1,299.00 ready for COD.",
            sender = "VM-AMAZON-S",
            sourceType = SourceType.SMS,
            referenceTimeMillis = day3
        )

        assertNotNull(emailOrder)
        assertNotNull(smsOutForDelivery)
        assertTrue(emailOrder!!.referenceKeys.contains("TX:4029918273"))
        assertTrue(smsOutForDelivery!!.referenceKeys.contains("TX:4029918273"))

        assertTrue(
            PaymentDeduplicator.shouldClub(
                emailOrder.toClubbable(),
                smsOutForDelivery.toClubbable()
            )
        )
    }

    @Test
    fun clubsMessagesWithSamePriceSameSenderAndSameDueDateWithoutOrderId() {
        val gmailBill = OnDeviceTransactionParser.parse(
            rawText = "HDFC Credit Card statement generated. Total Amount Due: ₹18,450.50. Due Date: 05 Dec 2026.",
            sender = "alerts@hdfcbank.net · user@gmail.com",
            sourceType = SourceType.GMAIL
        )
        val smsReminder = OnDeviceTransactionParser.parse(
            rawText = "Reminder: HDFC Bank Total Amt Due is Rs 18,450.50. Pay by 05-Dec-2026.",
            sender = "AX-HDFCBK-S",
            sourceType = SourceType.SMS
        )

        assertNotNull(gmailBill)
        assertNotNull(smsReminder)
        assertEquals(18450.50, gmailBill!!.amount, 0.01)
        assertEquals(18450.50, smsReminder!!.amount, 0.01)

        assertTrue(
            PaymentDeduplicator.shouldClub(
                gmailBill.toClubbable(),
                smsReminder.toClubbable()
            )
        )
    }

    @Test
    fun keepsDistinctOrdersSeparateEvenWhenSameSenderSamePriceAndSameDay() {
        val orderOne = OnDeviceTransactionParser.parse(
            rawText = "Out for delivery today: Amazon order #402-1111111. Please keep ₹499.00 ready for COD.",
            sender = "VM-AMAZON-S",
            sourceType = SourceType.SMS
        )
        val orderTwo = OnDeviceTransactionParser.parse(
            rawText = "Out for delivery today: Amazon order #402-2222222. Please keep ₹499.00 ready for COD.",
            sender = "VM-AMAZON-S",
            sourceType = SourceType.SMS
        )

        assertNotNull(orderOne)
        assertNotNull(orderTwo)
        assertFalse(
            PaymentDeduplicator.shouldClub(
                orderOne!!.toClubbable(),
                orderTwo!!.toClubbable()
            )
        )
    }

    @Test
    fun keepsDifferentSendersAndDifferentBillingMonthsSeparate() {
        val spotify = OnDeviceTransactionParser.parse(
            rawText = "Your Spotify Duo plan will auto-renew on 05 Dec 2026 for ₹149.00.",
            sender = "no-reply@spotify.com",
            sourceType = SourceType.GMAIL
        )!!
        val youtube = OnDeviceTransactionParser.parse(
            rawText = "Your YouTube Premium plan will auto-renew on 05 Dec 2026 for ₹149.00.",
            sender = "noreply@youtube.com",
            sourceType = SourceType.GMAIL
        )!!
        assertFalse(PaymentDeduplicator.shouldClub(spotify.toClubbable(), youtube.toClubbable()))

        val airtelNov = OnDeviceTransactionParser.parse(
            rawText = "Your Airtel Postpaid bill of Rs. 599.00 is due on 05 Nov 2026.",
            sender = "VM-AIRTEL-S",
            sourceType = SourceType.SMS
        )!!
        val airtelDec = OnDeviceTransactionParser.parse(
            rawText = "Your Airtel Postpaid bill of Rs. 599.00 is due on 05 Dec 2026.",
            sender = "VM-AIRTEL-S",
            sourceType = SourceType.SMS
        )!!
        assertFalse(PaymentDeduplicator.shouldClub(airtelNov.toClubbable(), airtelDec.toClubbable()))
    }

    private fun com.example.data.model.ParsedTransactionCandidate.toClubbable() = ClubbablePayment(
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
