package com.example

import com.duewise.engine.deduplication.PaymentDeduplicator as SharedPaymentDeduplicator
import com.duewise.engine.mime.GmailMimeExtractor
import com.duewise.engine.models.MimeBody
import com.duewise.engine.models.MimePayload
import com.duewise.engine.parser.OnDeviceTransactionParser as SharedParser
import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.data.model.SourceType
import com.example.scanner.ClubbablePayment
import com.example.scanner.OnDeviceTransactionParser
import com.example.scanner.PaymentDeduplicator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone

/**
 * Equivalence & regression verification confirming that :app's parser/deduplicator delegates
 * produce bit-for-bit identical outputs to shared/transaction-engine and preserve all pre-migration
 * Android classification, extraction, and clubbing behavior.
 */
class EngineEquivalenceTest {

    private val defaultTz = TimeZone.getDefault()
    private val fixedRefMillis = Calendar.getInstance(defaultTz).apply {
        set(2026, Calendar.NOVEMBER, 25, 10, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun appFacadeAndSharedEngineProduceIdenticalOutputsAcrossAllFixtures() {
        val fixtures = listOf(
            Triple(
                "Your Spotify Duo subscription of Rs. 149.00 will auto-renew on 28 Nov 2026 via UPI Autopay.",
                "AX-SPOTIFY",
                SourceType.SMS
            ),
            Triple(
                "Pre-debit notification: Your Netflix Standard UPI AutoPay mandate of Rs 649.00 will be debited on 02 Dec 2026.",
                "AX-HDFCBK",
                SourceType.SMS
            ),
            Triple(
                "Out for delivery: Your Amazon order #402-9918273 is arriving today. Please keep ₹1,299.00 ready for Cash on Delivery (COD).",
                "VM-AMAZON",
                SourceType.SMS
            ),
            Triple(
                "HDFC Credit Card statement generated. Total due: Rs 18,450.50. Minimum due: Rs 920.00. Due date: 05 Dec 2026.",
                "alerts@hdfcbank.net",
                SourceType.GMAIL
            ),
            Triple(
                "BESCOM Electricity Bill of Rs 1,420.00 is due on 30 Nov 2026. Pay before due date.",
                "JD-BESCOM",
                SourceType.SMS
            ),
            Triple(
                "Your Airtel Postpaid bill for mobile number 98xxxxxx10 has been generated. Please pay Rs. 589.00 before 05-Dec-2026.",
                "ebill@airtel.com · user@gmail.com",
                SourceType.GMAIL
            ),
            Triple(
                "Use OTP 482910 for your Amazon payment of Rs 599. Do not share.",
                "VM-AMAZON",
                SourceType.SMS
            ),
            Triple(
                "Special Offer! Get Netflix starting at ₹149/month. Subscribe now!",
                "VM-PROMO",
                SourceType.SMS
            ),
            Triple(
                "Thank you for your payment of Rs. 18,450.50 towards your HDFC Credit Card bill.",
                "alerts@hdfcbank.net",
                SourceType.GMAIL
            ),
            Triple(
                "Your Amazon COD order #402-9918273 of ₹1,299.00 has been delivered. Thank you!",
                "VM-AMAZON",
                SourceType.SMS
            )
        )

        fixtures.forEachIndexed { idx, (text, sender, sourceType) ->
            val appResult = OnDeviceTransactionParser.parse(
                rawText = text,
                sender = sender,
                sourceType = sourceType,
                referenceTimeMillis = fixedRefMillis,
                externalMessageId = "fixture_$idx"
            )
            val sharedResult = SharedParser.parse(
                rawText = text,
                sender = sender,
                sourceType = sourceType,
                referenceTimeMillis = fixedRefMillis,
                externalMessageId = "fixture_$idx"
            )
            assertEquals("Mismatch between app facade and shared engine at fixture $idx", sharedResult, appResult)
        }
    }

    @Test
    fun appDeduplicatorMatchesSharedDeduplicatorAndMimePipeline() {
        val htmlBill = """
            <html><body>
              <table>
                <tr><td>Airtel Postpaid Statement</td><td>Bill #AIR-55110</td></tr>
                <tr><td>Total Amount Due</td><td>&#8377;799.00</td></tr>
                <tr><td>Due Date</td><td>08 Dec 2026</td></tr>
              </table>
            </body></html>
        """.trimIndent()
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(htmlBill.toByteArray(StandardCharsets.UTF_8))

        val (primaryBody, _) = GmailMimeExtractor.extractReadableBodies(
            MimePayload(mimeType = "text/html", body = MimeBody(data = encoded))
        )

        val gmailCandidate = OnDeviceTransactionParser.parse(
            rawText = primaryBody,
            sender = "ebill@airtel.com · user@gmail.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = fixedRefMillis
        )
        val smsCandidate = OnDeviceTransactionParser.parse(
            rawText = "Airtel bill #AIR-55110 of Rs. 799.00 due on 08 Dec 2026.",
            sender = "VM-AIRTEL-S",
            sourceType = SourceType.SMS,
            referenceTimeMillis = fixedRefMillis
        )

        assertNotNull(gmailCandidate)
        assertNotNull(smsCandidate)
        assertEquals(DueCategory.BILL, gmailCandidate!!.category)
        assertEquals(BillingCycle.ONE_TIME, gmailCandidate.billingCycle)
        assertTrue(gmailCandidate.referenceKeys.contains("TX:AIR55110"))

        val clubA = ClubbablePayment(
            title = gmailCandidate.title,
            amount = gmailCandidate.amount,
            currencySymbol = gmailCandidate.currencySymbol,
            category = gmailCandidate.category,
            dueDateMillis = gmailCandidate.dueDateMillis,
            sourceSender = gmailCandidate.sourceSender,
            referenceKeys = gmailCandidate.referenceKeys,
            messageTimeMillis = gmailCandidate.messageTimeMillis
        )
        val clubB = ClubbablePayment(
            title = smsCandidate!!.title,
            amount = smsCandidate.amount,
            currencySymbol = smsCandidate.currencySymbol,
            category = smsCandidate.category,
            dueDateMillis = smsCandidate.dueDateMillis,
            sourceSender = smsCandidate.sourceSender,
            referenceKeys = smsCandidate.referenceKeys,
            messageTimeMillis = smsCandidate.messageTimeMillis
        )

        assertEquals(
            SharedPaymentDeduplicator.shouldClub(clubA, clubB, defaultTz),
            PaymentDeduplicator.shouldClub(clubA, clubB, defaultTz)
        )
        assertTrue(PaymentDeduplicator.shouldClub(clubA, clubB, defaultTz))
        assertNull(
            OnDeviceTransactionParser.parse(
                rawText = "OTP 112233 for Airtel payment",
                sender = "VM-AIRTEL",
                sourceType = SourceType.SMS
            )
        )
    }
}
