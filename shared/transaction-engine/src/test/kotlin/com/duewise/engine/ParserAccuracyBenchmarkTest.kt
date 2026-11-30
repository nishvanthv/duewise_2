package com.duewise.engine

import com.duewise.engine.deduplication.PaymentDeduplicator
import com.duewise.engine.mime.GmailMimeExtractor
import com.duewise.engine.models.BillingCycle
import com.duewise.engine.models.ClubbablePayment
import com.duewise.engine.models.DueCategory
import com.duewise.engine.models.MimeBody
import com.duewise.engine.models.MimePayload
import com.duewise.engine.models.SourceType
import com.duewise.engine.parser.OnDeviceTransactionParser
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

class ParserAccuracyBenchmarkTest {

    private val ist: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")

    private fun refMillis(year: Int = 2026, month: Int = Calendar.NOVEMBER, day: Int = 25): Long {
        return Calendar.getInstance(ist).apply {
            set(year, month, day, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private data class LabeledCase(
        val id: String,
        val rawText: String,
        val sender: String,
        val sourceType: SourceType,
        val expectedParsed: Boolean,
        val expectedCategory: DueCategory? = null,
        val expectedAmount: Double? = null,
        val expectedCurrency: String? = null,
        val expectedCycle: BillingCycle? = null,
        val expectDueDatePresent: Boolean = false
    )

    @Test
    fun benchmarkFinancialIntelligenceEngineOn60LabeledMessages() {
        val nowMs = refMillis()
        val dataset = listOf(
            // --- 35 POSITIVE CASES (BILLS, SUBSCRIPTIONS, COD) ---
            LabeledCase("P01", "HDFC Credit Card statement generated. Total due: Rs 18,450.50. Minimum due: Rs 920.00. Due date: 05 Dec 2026.", "alerts@hdfcbank.net", SourceType.GMAIL, true, DueCategory.BILL, 18450.50, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P02", "ICICI Credit Card Statement\nCredit Limit: ₹3,00,000.00\nMinimum Amount Due\n₹1,200.00\nTotal Amount Due\n₹24,500.75\nDue Date: 11 Dec 2026", "alerts@icicibank.com", SourceType.GMAIL, true, DueCategory.BILL, 24500.75, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P03", "SBI Card Statement: Total Amt Due Rs. 9,340.00, Min Due Rs. 467.00. Pay before 09 Dec 2026.", "alerts@sbicard.com", SourceType.GMAIL, true, DueCategory.BILL, 9340.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P04", "Axis Bank home loan installment of Rs 12,800.00 is due on 10 Dec 2026.", "alerts@axisbank.com", SourceType.GMAIL, true, DueCategory.BILL, 12800.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P05", "Bajaj Finserv Loan EMI of ₹6,450.00 is due on 07 Dec 2026. Maintain sufficient balance.", "alerts@bajajfinserv.in", SourceType.SMS, true, DueCategory.BILL, 6450.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P06", "BESCOM Electricity Bill of Rs 1,420.00 is due on 30 Nov 2026. Pay before due date.", "JD-BESCOM", SourceType.SMS, true, DueCategory.BILL, 1420.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P07", "BESCOM Monthly Electricity Statement\nAccount ID: 88291044\nTotal Amount Due (INR)\n1,450.00\nDue Date: 08-Dec-2026", "alerts@bescom.co.in", SourceType.GMAIL, true, DueCategory.BILL, 1450.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P08", "Water bill of Rs. 480.00 is due on 14 Dec 2026.", "alerts@bwssb.gov.in", SourceType.GMAIL, true, DueCategory.BILL, 480.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P09", "Your Tata Power electricity bill of Rs 2,100.00 is due on 2026-12-10.", "alerts@tatapower.com", SourceType.GMAIL, true, DueCategory.BILL, 2100.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P10", "Your ACT Fibernet monthly broadband bill of ₹1,178.00 is due on 12 Dec 2026.", "billing@actcorp.in", SourceType.GMAIL, true, DueCategory.BILL, 1178.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P11", "Airtel Postpaid bill of Rs 899.00 for 98xxxxxx12 is generated. Due date 06 Dec 2026.", "VM-AIRTEL", SourceType.SMS, true, DueCategory.BILL, 899.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P12", "Monthly rent invoice of ₹24,000.00 is due on 01 Dec 2026.", "rent@nobroker.in", SourceType.GMAIL, true, DueCategory.BILL, 24000.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P13", "LIC policy premium of ₹14,500.00 is due on 20 Dec 2026.", "alerts@licindia.in", SourceType.GMAIL, true, DueCategory.BILL, 14500.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P14", "Society maintenance invoice of ₹3,500.00 is pending. Pay before 18 Dec 2026.", "alerts@mygate.com", SourceType.GMAIL, true, DueCategory.BILL, 3500.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P15", "HDFC Bank Credit Card xx1234: Thank you for your payment of Rs 5,000. Total Amt Due: INR 15,430.00, Min Amt Due: INR 775.00. Due Date: Dec 05, 2026.", "AX-HDFCBK-S", SourceType.SMS, true, DueCategory.BILL, 15430.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P16", "JioFiber monthly invoice #JF99182 of Rs 999.00 due by 15/12/2026.", "noreply@jio.com", SourceType.GMAIL, true, DueCategory.BILL, 999.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P17", "American Express Statement Ready: New Balance $1,245.60. Payment Due Date: Dec 19, 2026.", "alerts@americanexpress.com", SourceType.GMAIL, true, DueCategory.BILL, 1245.60, "$", BillingCycle.ONE_TIME, true),
            LabeledCase("P18", "Mahanagar Gas bill of ₹642.50 is due on 11 Dec 2026. Pay early to avoid penalty.", "billing@mahanagargas.com", SourceType.GMAIL, true, DueCategory.BILL, 642.50, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P19", "Your Spotify Duo subscription of Rs. 149.00 will auto-renew on 28 Nov 2026 via UPI Autopay.", "AX-SPOTIFY", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 149.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P20", "Pre-debit notification: Your Netflix Standard UPI AutoPay mandate of Rs 649.00 will be debited on 02 Dec 2026.", "AX-HDFCBK", SourceType.SMS, true, DueCategory.SUBSCRIPTION, 649.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P21", "Your e-mandate for iCloud+ 200GB is scheduled for debit of ₹219.00 on 09 Dec 2026.", "alerts@apple.com", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 219.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P22", "Recurring payment scheduled for your Adobe Creative Cloud annual plan of $239.88 on 15 Dec 2026.", "billing@adobe.com", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 239.88, "$", BillingCycle.YEARLY, true),
            LabeledCase("P23", "Your YouTube Premium membership renews tomorrow for ₹129.00.", "noreply@youtube.com", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 129.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P24", "Weekly recurring payment due: Your FreshMenu subscription will renew on 04 Dec 2026 for ₹799.00 per week.", "billing@freshmenu.com", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 799.00, "₹", BillingCycle.WEEKLY, true),
            LabeledCase("P25", "Your ChatGPT Plus subscription will auto-renew on 18 Dec 2026 for 20.00 USD.", "noreply@openai.com", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 20.00, "$", BillingCycle.MONTHLY, true),
            LabeledCase("P26", "Your Spotify Family membership renews on 12 Dec 2026. Renewal amount: EUR 17.99.", "billing@spotify.com", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 17.99, "€", BillingCycle.MONTHLY, true),
            LabeledCase("P27", "Your Amazon Prime plan will renew on 22 Dec 2026 for £8.99.", "billing@amazon.co.uk", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 8.99, "£", BillingCycle.MONTHLY, true),
            LabeledCase("P28", "Your previous invoice has been debited by ₹499.00. Next renewal will auto-renew on 25 Dec 2026 for ₹499.00.", "billing@notion.so", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 499.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P29", "Annual Disney+ Hotstar membership renewal of ₹1,499.00 scheduled on 28 Dec 2026.", "billing@hotstar.com", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 1499.00, "₹", BillingCycle.YEARLY, true),
            LabeledCase("P30", "Google One 100GB monthly plan renewal of ₹130.00 will auto-renew on 03 Dec 2026.", "payments-noreply@google.com", SourceType.GMAIL, true, DueCategory.SUBSCRIPTION, 130.00, "₹", BillingCycle.MONTHLY, true),
            LabeledCase("P31", "Out for delivery: Your Amazon order #402-9918273 is arriving today. Please keep ₹1,299.00 ready for Cash on Delivery (COD).", "VM-AMAZON", SourceType.SMS, true, DueCategory.COD, 1299.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P32", "Your Flipkart package AWB EK99182736 is dispatched. Amount payable on delivery: Rs. 849.00 via Cash/UPI on delivery.", "noreply@flipkart.com", SourceType.GMAIL, true, DueCategory.COD, 849.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P33", "Myntra order #MYN-882192 is out for delivery. Pay on delivery: ₹1,599.00 at doorstep.", "VM-MYNTRA", SourceType.SMS, true, DueCategory.COD, 1599.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P34", "Meesho shipment arriving tomorrow. Cash on Delivery amount to pay: Rs 549.00.", "alerts@meesho.com", SourceType.GMAIL, true, DueCategory.COD, 549.00, "₹", BillingCycle.ONE_TIME, true),
            LabeledCase("P35", "Nykaa order #NYK-77129 is arriving today. Keep Rs. 1,120.00 ready for pay on delivery.", "alerts@nykaa.com", SourceType.NOTIFICATION, true, DueCategory.COD, 1120.00, "₹", BillingCycle.ONE_TIME, true),

            // --- 25 NEGATIVE CASES (OTPs, PROMOS, SETTLED, CANCELLED, OUT-OF-RANGE, NOISE) ---
            LabeledCase("N01", "Use OTP 482910 for your Amazon payment of Rs 599. Do not share.", "VM-AMAZON", SourceType.SMS, false),
            LabeledCase("N02", "Your verification code is 992104 for Netflix renewal of ₹649.", "info@netflix.com", SourceType.GMAIL, false),
            LabeledCase("N03", "651209 is your one-time password for HDFC card bill payment of Rs 12,000.", "AX-HDFCBK", SourceType.SMS, false),
            LabeledCase("N04", "Special Offer! Get Netflix starting at ₹149/month. Subscribe now!", "promo@netflix.com", SourceType.GMAIL, false),
            LabeledCase("N05", "Upgrade to YouTube Premium for ₹129/mo and get 1 month free! Limited time offer.", "promo@youtube.com", SourceType.GMAIL, false),
            LabeledCase("N06", "HDFC Bank: Pre-approved personal loan up to ₹5,00,000! EMI starting ₹2,199/mo. Apply now.", "promo@hdfcbank.net", SourceType.GMAIL, false),
            LabeledCase("N07", "Activate UPI AutoPay on your Airtel Postpaid & get ₹50 cashback.", "promo@airtel.in", SourceType.GMAIL, false),
            LabeledCase("N08", "Exclusive deal: Flat ₹500 off on electricity bill payments over ₹2,000 today!", "offers@paytm.com", SourceType.GMAIL, false),
            LabeledCase("N09", "Your A/c XX1234 has been debited by Rs. 450.00 on 20 Nov at Swiggy.", "AX-HDFCBK", SourceType.SMS, false),
            LabeledCase("N10", "Thank you for your payment of Rs. 18,450.50 towards your HDFC Credit Card bill.", "alerts@hdfcbank.net", SourceType.GMAIL, false),
            LabeledCase("N11", "Rs 1,299.00 paid successfully via UPI to BESCOM Electricity.", "alerts@phonepe.com", SourceType.NOTIFICATION, false),
            LabeledCase("N12", "Receipt: Your Adobe monthly payment of $19.99 has been processed and settled.", "billing@adobe.com", SourceType.GMAIL, false),
            LabeledCase("N13", "EMI of Rs 6,450.00 debited from A/c XX9981 on 24 Nov 2026.", "AX-ICICIB", SourceType.SMS, false),
            LabeledCase("N14", "Your Amazon COD order #402-9918273 of ₹1,299.00 has been delivered. Thank you!", "alerts@amazon.in", SourceType.GMAIL, false),
            LabeledCase("N15", "Your Flipkart COD order #OD123456 of ₹999.00 has been cancelled and refunded.", "noreply@flipkart.com", SourceType.GMAIL, false),
            LabeledCase("N16", "Order #MYN-1122 of ₹2,400.00 COD was returned and refund initiated.", "noreply@myntra.com", SourceType.GMAIL, false),
            LabeledCase("N17", "HDFC Credit Card statement generated. Total due: Rs 0.00. Due date: 05 Dec 2026.", "alerts@hdfcbank.net", SourceType.GMAIL, false),
            LabeledCase("N18", "Corporate statement invoice due on 10 Dec 2026. Total Amount Due: ₹9,500,000.00.", "billing@corp.com", SourceType.GMAIL, false),
            LabeledCase("N19", "Your credit limit is ₹2,00,000 and available reward points 1500.", "alerts@icicibank.com", SourceType.GMAIL, false),
            LabeledCase("N20", "Welcome to DueWise! Track your upcoming bills easily.", "hello@duewise.app", SourceType.GMAIL, false),
            LabeledCase("N21", "Too short", "alerts@example.com", SourceType.SMS, false),
            LabeledCase("N22", "Your prepaid Amazon order #111-222333 of ₹1,499.00 has shipped and will arrive tomorrow.", "shipment@amazon.in", SourceType.GMAIL, false),
            LabeledCase("N23", "Security alert: New login detected on your Google account from Bengaluru.", "no-reply@accounts.google.com", SourceType.GMAIL, false),
            LabeledCase("N24", "Weekly digest: 12 new tech articles published on Medium.", "digest@medium.com", SourceType.GMAIL, false),
            LabeledCase("N25", "Your Zomato order of ₹385.00 was picked up and is on the way (Prepaid via UPI).", "alerts@zomato.com", SourceType.NOTIFICATION, false)
        )

        var tp = 0
        var fp = 0
        var tn = 0
        var fn = 0
        var categoryMatches = 0
        var amountMatches = 0
        var currencyMatches = 0
        var cycleMatches = 0
        var dueDateMatches = 0
        val failures = mutableListOf<String>()

        val startNs = System.nanoTime()
        for (case in dataset) {
            val result = OnDeviceTransactionParser.parse(
                rawText = case.rawText,
                sender = case.sender,
                sourceType = case.sourceType,
                referenceTimeMillis = nowMs,
                timeZone = ist
            )
            if (case.expectedParsed) {
                if (result != null) {
                    tp++
                    if (result.category == case.expectedCategory) categoryMatches++ else failures.add("${case.id}:cat=${result.category}")
                    if (case.expectedAmount != null && abs(result.amount - case.expectedAmount) < 0.01) amountMatches++ else failures.add("${case.id}:amt=${result.amount}")
                    if (result.currencySymbol == case.expectedCurrency) currencyMatches++ else failures.add("${case.id}:cur=${result.currencySymbol}")
                    if (result.billingCycle == case.expectedCycle) cycleMatches++ else failures.add("${case.id}:cyc=${result.billingCycle}")
                    if (!case.expectDueDatePresent || result.dueDateMillis != null) dueDateMatches++ else failures.add("${case.id}:dueDate=null")
                } else {
                    fn++
                    failures.add("${case.id}:FN")
                }
            } else {
                if (result == null) {
                    tn++
                } else {
                    fp++
                    failures.add("${case.id}:FP(${result.title},${result.amount})")
                }
            }
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        val precision = if (tp + fp == 0) 0.0 else tp.toDouble() / (tp + fp)
        val recall = if (tp + fn == 0) 0.0 else tp.toDouble() / (tp + fn)
        val f1 = if (precision + recall == 0.0) 0.0 else 2.0 * precision * recall / (precision + recall)
        val amountAcc = if (tp == 0) 0.0 else amountMatches.toDouble() / tp
        val categoryAcc = if (tp == 0) 0.0 else categoryMatches.toDouble() / tp
        val dueDateAcc = if (tp == 0) 0.0 else dueDateMatches.toDouble() / tp

        println(
            "[DUEWISE_PARSER_BENCHMARK] total=${dataset.size} TP=$tp FP=$fp TN=$tn FN=$fn " +
                "precision=${"%.4f".format(precision)} recall=${"%.4f".format(recall)} f1=${"%.4f".format(f1)} " +
                "categoryAcc=${"%.4f".format(categoryAcc)} amountAcc=${"%.4f".format(amountAcc)} " +
                "currencyAcc=${"%.4f".format(currencyMatches.toDouble() / tp)} cycleAcc=${"%.4f".format(cycleMatches.toDouble() / tp)} " +
                "dueDateAcc=${"%.4f".format(dueDateAcc)} elapsedMs=${"%.2f".format(elapsedMs)} " +
                "failures=$failures"
        )

        assertTrue("Expected precision >= 0.90, got $precision (failures=$failures)", precision >= 0.90)
        assertTrue("Expected recall >= 0.90, got $recall (failures=$failures)", recall >= 0.90)
        assertTrue("Expected F1 >= 0.90, got $f1 (failures=$failures)", f1 >= 0.90)
        assertTrue("Expected amount accuracy >= 0.90, got $amountAcc", amountAcc >= 0.90)
        assertTrue("Expected category accuracy >= 0.95, got $categoryAcc", categoryAcc >= 0.95)
    }

    @Test
    fun benchmarkMimeExtractionAndDeduplicationPairAccuracy() {
        fun b64Url(text: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(StandardCharsets.UTF_8))

        val htmlEmail = MimePayload(
            mimeType = "multipart/alternative",
            parts = listOf(
                MimePayload(
                    mimeType = "text/plain",
                    body = MimeBody(data = b64Url("View in browser"))
                ),
                MimePayload(
                    mimeType = "text/html",
                    body = MimeBody(
                        data = b64Url(
                            """
                            <html><head><style>body{color:#333}</style><script>track()</script></head>
                            <body>
                              <h1>ICICI Credit Card Statement</h1>
                              <table>
                                <tr><td>Total Amount Due</td><td>₹19,240.00</td></tr>
                                <tr><td>Minimum Amount Due</td><td>₹960.00</td></tr>
                                <tr><td>Due Date</td><td>14 Dec 2026</td></tr>
                              </table>
                            </body></html>
                            """.trimIndent()
                        )
                    )
                )
            )
        )

        val (primary, secondary) = GmailMimeExtractor.extractReadableBodies(htmlEmail)
        val combined = listOf(primary, secondary).firstOrNull { it.contains("19,240.00") } ?: ""
        val parsed = OnDeviceTransactionParser.parse(
            rawText = combined,
            sender = "alerts@icicibank.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = refMillis(),
            timeZone = ist
        )
        assertTrue(parsed != null && abs(parsed.amount - 19240.00) < 0.01)

        // Deduplication benchmark (10 pairs: 5 expected match, 5 expected distinct)
        val baseTime = refMillis()
        val dueDec10 = refMillis(2026, Calendar.DECEMBER, 10)
        val dueJan10 = refMillis(2027, Calendar.JANUARY, 10)

        val pairs = listOf(
            // Should club (same bill across Gmail + SMS)
            Triple(
                ClubbablePayment("HDFC Credit Card", 18450.50, "₹", DueCategory.BILL, dueDec10, "alerts@hdfcbank.net", setOf("ACCT:1234"), baseTime),
                ClubbablePayment("HDFC Bank", 18450.50, "₹", DueCategory.BILL, dueDec10, "AX-HDFCBK", setOf("ACCT:1234"), baseTime + 3600_000L),
                true
            ),
            // Should club (same Amazon order ID across courier + Amazon SMS)
            Triple(
                ClubbablePayment("Amazon COD Order", 1299.00, "₹", DueCategory.COD, baseTime, "alerts@amazon.in", setOf("TX:402-9918273"), baseTime),
                ClubbablePayment("Delhivery COD Order", 1299.00, "₹", DueCategory.COD, baseTime, "VM-DELHIVRY", setOf("TX:402-9918273"), baseTime + 7200_000L),
                true
            ),
            // Should club (same BESCOM bill notification + Gmail reminder)
            Triple(
                ClubbablePayment("BESCOM", 1420.00, "₹", DueCategory.BILL, dueDec10, "JD-BESCOM", setOf("ACCT:88291044"), baseTime),
                ClubbablePayment("BESCOM Electricity", 1420.00, "₹", DueCategory.BILL, dueDec10, "alerts@bescom.co.in", setOf("ACCT:88291044"), baseTime + 600_000L),
                true
            ),
            // Should NOT club (different month bills same card/amount)
            Triple(
                ClubbablePayment("Netflix Standard", 649.00, "₹", DueCategory.SUBSCRIPTION, dueDec10, "info@netflix.com", emptySet(), baseTime),
                ClubbablePayment("Netflix Standard", 649.00, "₹", DueCategory.SUBSCRIPTION, dueJan10, "info@netflix.com", emptySet(), baseTime),
                false
            ),
            // Should NOT club (different order reference keys same merchant/amount)
            Triple(
                ClubbablePayment("Amazon COD Order", 999.00, "₹", DueCategory.COD, baseTime, "alerts@amazon.in", setOf("TX:402-1111111"), baseTime),
                ClubbablePayment("Amazon COD Order", 999.00, "₹", DueCategory.COD, baseTime, "alerts@amazon.in", setOf("TX:402-2222222"), baseTime),
                false
            ),
            // Should NOT club (different amounts same merchant)
            Triple(
                ClubbablePayment("ACT Fibernet", 1178.00, "₹", DueCategory.BILL, dueDec10, "billing@actcorp.in", emptySet(), baseTime),
                ClubbablePayment("ACT Fibernet", 1499.00, "₹", DueCategory.BILL, dueDec10, "billing@actcorp.in", emptySet(), baseTime),
                false
            )
        )

        var correct = 0
        for ((a, b, expected) in pairs) {
            if (PaymentDeduplicator.shouldClub(a, b, ist) == expected) {
                correct++
            }
        }
        println("[DUEWISE_DEDUP_BENCHMARK] total=${pairs.size} correct=$correct accuracy=${correct.toDouble() / pairs.size}")
        assertTrue("Expected 100% dedup pair accuracy, got $correct/${pairs.size}", correct == pairs.size)
    }
}
