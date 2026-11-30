package com.duewise.engine

import com.duewise.engine.dates.DueDateExtractor
import com.duewise.engine.models.BillingCycle
import com.duewise.engine.models.DueCategory
import com.duewise.engine.models.SourceType
import com.duewise.engine.models.TransactionParseInput
import com.duewise.engine.models.ValidationResult
import com.duewise.engine.parser.OnDeviceTransactionParser
import com.duewise.engine.validation.CandidateValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class TransactionParserRegressionTest {

    private val ist = TimeZone.getTimeZone("Asia/Kolkata")
    private val utc = TimeZone.getTimeZone("UTC")
    private val ny = TimeZone.getTimeZone("America/New_York")

    private fun refDate(year: Int, month: Int, day: Int, tz: TimeZone = ist): Long {
        return Calendar.getInstance(tz).apply {
            set(year, month, day, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    @Test
    fun parsesAllBillSubcategoriesAccurately() {
        val cases = listOf(
            "HDFC Credit Card statement generated. Total due: Rs 18,450.50. Minimum due: Rs 920.00. Due date: 05 Dec 2026." to
                Triple("HDFC Credit Card", 18450.50, BillingCycle.ONE_TIME),
            "Bajaj Finserv Loan EMI of ₹6,450.00 is due on 07 Dec 2026. Please maintain sufficient balance." to
                Triple("Bajaj Finserv", 6450.0, BillingCycle.ONE_TIME),
            "Axis Bank home loan installment of Rs 12,800.00 is due on 10 Dec 2026." to
                Triple("Axis Bank", 12800.0, BillingCycle.ONE_TIME),
            "BESCOM Electricity Bill of Rs 1,420.00 is due on 30 Nov 2026. Pay before due date." to
                Triple("BESCOM", 1420.0, BillingCycle.ONE_TIME),
            "Water bill of Rs. 480.00 is due on 14 Dec 2026." to
                Triple("Bwssb", 480.0, BillingCycle.ONE_TIME),
            "Your ACT Fibernet monthly broadband bill of ₹1,178.00 is due on 12 Dec 2026." to
                Triple("ACT Fibernet", 1178.0, BillingCycle.MONTHLY),
            "Monthly rent invoice of ₹24,000.00 is due on 01 Dec 2026." to
                Triple("Nobroker", 24000.0, BillingCycle.MONTHLY),
            "LIC policy premium of ₹14,500.00 is due on 20 Dec 2026." to
                Triple("LIC", 14500.0, BillingCycle.ONE_TIME),
            "Society maintenance invoice of ₹3,500.00 is pending. Pay before 18 Dec 2026." to
                Triple("Mygate", 3500.0, BillingCycle.ONE_TIME)
        )

        val senders = listOf(
            "alerts@hdfcbank.net",
            "alerts@bajajfinserv.in",
            "alerts@axisbank.com",
            "JD-BESCOM",
            "alerts@bwssb.gov.in",
            "billing@actcorp.in",
            "rent@nobroker.in",
            "alerts@licindia.in",
            "alerts@mygate.com"
        )

        cases.forEachIndexed { idx, (text, expected) ->
            val parsed = OnDeviceTransactionParser.parse(
                rawText = text,
                sender = senders[idx],
                sourceType = SourceType.GMAIL,
                referenceTimeMillis = refDate(2026, Calendar.NOVEMBER, 25),
                timeZone = ist
            )
            assertNotNull("Expected bill to parse at index $idx: $text", parsed)
            assertEquals(DueCategory.BILL, parsed!!.category)
            assertEquals(expected.first, parsed.title)
            assertEquals(expected.second, parsed.amount, 0.01)
            assertEquals(expected.third, parsed.billingCycle)
            assertNotNull(parsed.dueDateMillis)
        }
    }

    @Test
    fun parsesAllSubscriptionAndMandateSubcategories() {
        val fixtures = listOf(
            "Your Spotify Duo subscription of Rs. 149.00 will auto-renew on 28 Nov 2026 via UPI Autopay." to
                Triple("Spotify Duo", 149.0, BillingCycle.MONTHLY),
            "Pre-debit notification: Your Netflix Standard UPI AutoPay mandate of Rs 649.00 will be debited on 02 Dec 2026." to
                Triple("Netflix Standard", 649.0, BillingCycle.MONTHLY),
            "Your e-mandate for iCloud+ 200GB is scheduled for debit of ₹219.00 on 09 Dec 2026." to
                Triple("iCloud+ 200GB", 219.0, BillingCycle.MONTHLY),
            "Recurring payment scheduled for your Adobe Creative Cloud annual plan of $239.88 on 15 Dec 2026." to
                Triple("Adobe", 239.88, BillingCycle.YEARLY),
            "Your YouTube Premium membership renews tomorrow for ₹129.00." to
                Triple("YouTube Premium", 129.0, BillingCycle.MONTHLY),
            "Weekly recurring payment due: Your FreshMenu subscription will renew on 04 Dec 2026 for ₹799.00 per week." to
                Triple("FreshMenu", 799.0, BillingCycle.WEEKLY)
        )
        val senders = listOf(
            "AX-SPOTIFY", "AX-HDFCBK", "alerts@apple.com", "billing@adobe.com",
            "noreply@youtube.com", "billing@freshmenu.com"
        )

        fixtures.forEachIndexed { idx, (text, expected) ->
            val parsed = OnDeviceTransactionParser.parse(
                rawText = text,
                sender = senders[idx],
                sourceType = SourceType.GMAIL,
                referenceTimeMillis = refDate(2026, Calendar.NOVEMBER, 25),
                timeZone = ist
            )
            assertNotNull("Expected subscription to parse at index $idx", parsed)
            assertEquals(DueCategory.SUBSCRIPTION, parsed!!.category)
            assertEquals(expected.first, parsed.title)
            assertEquals(expected.second, parsed.amount, 0.01)
            assertEquals(expected.third, parsed.billingCycle)
        }
    }

    @Test
    fun parsesAllCodVariants() {
        val cash = OnDeviceTransactionParser.parse(
            rawText = "Out for delivery: Your Amazon order #402-9918273 is arriving today. Please keep ₹1,299.00 ready for Cash on Delivery (COD).",
            sender = "VM-AMAZON",
            sourceType = SourceType.SMS,
            referenceTimeMillis = refDate(2026, Calendar.NOVEMBER, 25),
            timeZone = ist
        )
        assertNotNull(cash)
        assertEquals(DueCategory.COD, cash!!.category)
        assertEquals("Amazon COD Order", cash.title)
        assertEquals(1299.0, cash.amount, 0.01)
        assertEquals(BillingCycle.ONE_TIME, cash.billingCycle)

        val upiOnDelivery = OnDeviceTransactionParser.parse(
            rawText = "Your Flipkart package AWB EK99182736 is dispatched. Amount payable on delivery: Rs. 849.00 via Cash/UPI on delivery.",
            sender = "noreply@flipkart.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = refDate(2026, Calendar.NOVEMBER, 25),
            timeZone = ist
        )
        assertNotNull(upiOnDelivery)
        assertEquals(DueCategory.COD, upiOnDelivery!!.category)
        assertEquals("Flipkart COD Order", upiOnDelivery.title)
        assertEquals(849.0, upiOnDelivery.amount, 0.01)
        assertNotNull(upiOnDelivery.dueDateMillis) // dispatched -> +2 days fallback

        val payOnDelivery = OnDeviceTransactionParser.parse(
            rawText = "Myntra order #MYN-882192 is out for delivery. Pay on delivery: ₹1,599.00 at doorstep.",
            sender = "VM-MYNTRA",
            sourceType = SourceType.SMS,
            referenceTimeMillis = refDate(2026, Calendar.NOVEMBER, 25),
            timeZone = ist
        )
        assertNotNull(payOnDelivery)
        assertEquals(DueCategory.COD, payOnDelivery!!.category)
        assertEquals("Myntra COD Order", payOnDelivery.title)
        assertEquals(1599.0, payOnDelivery.amount, 0.01)
    }

    @Test
    fun rejectsOtpPromosSettledPaymentsAndOutOfRangeAmounts() {
        val rejectedMessages = listOf(
            "Use OTP 482910 for your Amazon payment of Rs 599. Do not share.",
            "Your login code is 992104 for Netflix renewal of ₹649.",
            "Special Offer! Get Netflix starting at ₹149/month. Subscribe now!",
            "Upgrade to YouTube Premium for ₹129/mo and get 1 month free! Limited time offer.",
            "HDFC Bank: Pre-approved personal loan up to ₹5,00,000! EMI starting ₹2,199/mo. Apply now.",
            "Activate UPI AutoPay on your Airtel Postpaid & get ₹50 cashback.",
            "Your A/c XX1234 has been debited by Rs. 450.00 on 20 Nov at Swiggy.",
            "Thank you for your payment of Rs. 18,450.50 towards your HDFC Credit Card bill.",
            "Your Amazon COD order #402-9918273 of ₹1,299.00 has been delivered. Thank you!",
            "Your Flipkart COD order #OD123456 of ₹999.00 has been cancelled and refunded.",
            "HDFC Credit Card statement generated. Total due: Rs 0.00. Due date: 05 Dec 2026.",
            "Corporate statement invoice due on 10 Dec 2026. Total Amount Due: ₹9,500,000.00.",
            "Too short",
            "Your credit limit is ₹2,00,000 and reward points 1500."
        )

        rejectedMessages.forEach { msg ->
            assertNull(
                "Expected rejection for: $msg",
                OnDeviceTransactionParser.parse(
                    rawText = msg,
                    sender = "alerts@example.com",
                    sourceType = SourceType.GMAIL
                )
            )
        }
    }

    @Test
    fun supportsFutureRenewalOrDueOverrideWhenSettledTextAlsoPresent() {
        val sms = "HDFC Bank Credit Card xx1234: Thank you for your payment of Rs 5,000. Total Amt Due: INR 15,430.00, Min Amt Due: INR 775.00. Due Date: Dec 05, 2026. Pay via PayZapp for cashback. T&C apply."
        val parsed = OnDeviceTransactionParser.parse(
            rawText = sms,
            sender = "AX-HDFCBK-S",
            sourceType = SourceType.SMS
        )
        assertNotNull(parsed)
        assertEquals("HDFC Bank", parsed!!.title)
        assertEquals(DueCategory.BILL, parsed.category)
        assertEquals(15430.0, parsed.amount, 0.01)

        val renewalWithPastDebit = "Your previous invoice has been debited by ₹499.00. Next renewal will auto-renew on 25 Dec 2026 for ₹499.00."
        val sub = OnDeviceTransactionParser.parse(
            rawText = renewalWithPastDebit,
            sender = "billing@notion.so",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(sub)
        assertEquals(DueCategory.SUBSCRIPTION, sub!!.category)
        assertEquals("Notion", sub.title)
        assertEquals(499.0, sub.amount, 0.01)
    }

    @Test
    fun extractsMultiCurrencySuffixAmountsAndCurrencyLessTableCells() {
        val usd = OnDeviceTransactionParser.parse(
            rawText = "Your ChatGPT Plus subscription will auto-renew on 18 Dec 2026 for 20.00 USD.",
            sender = "noreply@openai.com",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(usd)
        assertEquals("$", usd!!.currencySymbol)
        assertEquals(20.0, usd.amount, 0.01)

        val eur = OnDeviceTransactionParser.parse(
            rawText = "Your Spotify Family membership renews on 12 Dec 2026. Renewal amount: EUR 17.99.",
            sender = "billing@spotify.com",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(eur)
        assertEquals("€", eur!!.currencySymbol)
        assertEquals(17.99, eur.amount, 0.01)

        val gbp = OnDeviceTransactionParser.parse(
            rawText = "Your Amazon Prime plan will renew on 22 Dec 2026 for £8.99.",
            sender = "billing@amazon.co.uk",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(gbp)
        assertEquals("£", gbp!!.currencySymbol)
        assertEquals(8.99, gbp.amount, 0.01)

        val tablePrecedingLine = """
            ICICI Credit Card Statement
            Credit Limit: ₹3,00,000.00
            Available Balance: ₹2,40,000.00
            Late Fee: ₹500.00
            Minimum Amount Due
            ₹1,200.00
            Total Amount Due
            ₹24,500.75
            Due Date: 11 Dec 2026
        """.trimIndent()
        val cc = OnDeviceTransactionParser.parse(
            rawText = tablePrecedingLine,
            sender = "alerts@icicibank.com",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(cc)
        assertEquals("ICICI Credit Card", cc!!.title)
        assertEquals(24500.75, cc.amount, 0.01)

        val currencyLessTable = """
            BESCOM Monthly Electricity Statement
            Account ID: 88291044
            Total Amount Due (INR)
            1,450.00
            Due Date: 08-Dec-2026
        """.trimIndent()
        val bescom = OnDeviceTransactionParser.parse(
            rawText = currencyLessTable,
            sender = "alerts@bescom.co.in",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(bescom)
        assertEquals(1450.0, bescom!!.amount, 0.01)
        assertEquals("₹", bescom.currencySymbol)
    }

    @Test
    fun parsesAllDueDateFormatsAndRespectsTimezoneConsistency() {
        val baseIst = refDate(2026, Calendar.NOVEMBER, 25, ist)

        val iso = OnDeviceTransactionParser.parse(
            rawText = "Your Tata Power electricity bill of Rs 2,100.00 is due on 2026-12-10.",
            sender = "alerts@tatapower.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = baseIst,
            timeZone = ist
        )!!
        val slash = OnDeviceTransactionParser.parse(
            rawText = "Your Tata Power electricity bill of Rs 2,100.00 is due on 10/12/2026.",
            sender = "alerts@tatapower.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = baseIst,
            timeZone = ist
        )!!
        val dMonY = OnDeviceTransactionParser.parse(
            rawText = "Your Tata Power electricity bill of Rs 2,100.00 is due on 10th Dec 2026.",
            sender = "alerts@tatapower.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = baseIst,
            timeZone = ist
        )!!
        val monDY = OnDeviceTransactionParser.parse(
            rawText = "Your Tata Power electricity bill of Rs 2,100.00 is due on Dec 10, 2026.",
            sender = "alerts@tatapower.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = baseIst,
            timeZone = ist
        )!!

        assertEquals(iso.dueDateMillis, slash.dueDateMillis)
        assertEquals(iso.dueDateMillis, dMonY.dueDateMillis)
        assertEquals(iso.dueDateMillis, monDY.dueDateMillis)
        assertTrue(DueDateExtractor.isSameCalendarDay(iso.dueDateMillis!!, refDate(2026, Calendar.DECEMBER, 10, ist), ist))

        // Year rollover check: if ref is Dec 20, 2026 and date says "10 Jan", should resolve to Jan 2027
        val dec20 = refDate(2026, Calendar.DECEMBER, 20, ist)
        val janRollover = OnDeviceTransactionParser.parse(
            rawText = "Airtel bill: Rs 599 due 10 Jan",
            sender = "VM-AIRTEL-S",
            sourceType = SourceType.SMS,
            referenceTimeMillis = dec20,
            timeZone = ist
        )!!
        val rolledCal = Calendar.getInstance(ist).apply { timeInMillis = janRollover.dueDateMillis!! }
        assertEquals(2027, rolledCal.get(Calendar.YEAR))
        assertEquals(Calendar.JANUARY, rolledCal.get(Calendar.MONTH))

        // Timezone consistency check for "today" across UTC vs NY
        val lateUtc = Calendar.getInstance(utc).apply {
            set(2026, Calendar.NOVEMBER, 28, 3, 0, 0) // 2026-11-28 in UTC, 2026-11-27 22:00 in NY
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val parsedUtc = OnDeviceTransactionParser.parse(
            rawText = "Your Netflix plan renews today for $15.49.",
            sender = "info@netflix.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = lateUtc,
            timeZone = utc
        )!!
        val parsedNy = OnDeviceTransactionParser.parse(
            rawText = "Your Netflix plan renews today for $15.49.",
            sender = "info@netflix.com",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = lateUtc,
            timeZone = ny
        )!!
        val calUtc = Calendar.getInstance(utc).apply { timeInMillis = parsedUtc.dueDateMillis!! }
        val calNy = Calendar.getInstance(ny).apply { timeInMillis = parsedNy.dueDateMillis!! }
        assertEquals(28, calUtc.get(Calendar.DAY_OF_MONTH))
        assertEquals(27, calNy.get(Calendar.DAY_OF_MONTH))
        assertNotEquals(parsedUtc.dueDateMillis, parsedNy.dueDateMillis)
    }

    @Test
    fun handlesNotificationAppDisplayNamesAndDeterministicFingerprints() {
        val genericAppNotif = OnDeviceTransactionParser.parse(
            rawText = "Membership renewal due tomorrow for $9.99.",
            sender = "Renewal alert",
            sourceType = SourceType.NOTIFICATION,
            appDisplayName = "Gmail"
        )
        assertNotNull(genericAppNotif)
        assertEquals("Renewal alert", genericAppNotif!!.title)

        val specificAppNotif = OnDeviceTransactionParser.parse(
            rawText = "Your monthly membership plan renews tomorrow for $12.99.",
            sender = "Renewal notice",
            sourceType = SourceType.NOTIFICATION,
            appDisplayName = "CrunchyStream"
        )
        assertNotNull(specificAppNotif)
        assertEquals("CrunchyStream", specificAppNotif!!.title)

        val input = TransactionParseInput(
            rawText = "BESCOM Electricity Bill of Rs 1,420.00 is due on 30 Nov 2026.",
            sender = "JD-BESCOM",
            sourceType = SourceType.GMAIL,
            referenceTimeMillis = refDate(2026, Calendar.NOVEMBER, 25),
            externalMessageId = "acc_msg_1"
        )
        val first = OnDeviceTransactionParser.parse(input, ist)!!
        val second = OnDeviceTransactionParser.parse(input, ist)!!
        assertEquals(first, second)
        assertEquals(32, first.sourceFingerprint.length)
        assertEquals(ValidationResult.Valid, CandidateValidator.validateCandidate(first))
    }
}
