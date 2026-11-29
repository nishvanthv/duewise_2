package com.example

import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.data.model.SourceType
import com.example.scanner.OnDeviceTransactionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OnDeviceTransactionParserTest {

    @Test
    fun parsesSubscriptionRenewalWithPlanTitle() {
        val result = OnDeviceTransactionParser.parse(
            rawText = "Your Spotify Duo subscription of Rs. 149.00 will auto-renew on 28 Nov 2026 via UPI Autopay.",
            sender = "AX-SPOTIFY",
            sourceType = SourceType.SMS
        )
        assertNotNull(result)
        assertEquals("Spotify Duo", result!!.title)
        assertEquals(DueCategory.SUBSCRIPTION, result.category)
        assertEquals(149.0, result.amount, 0.01)
        assertEquals("₹", result.currencySymbol)
        assertEquals(BillingCycle.MONTHLY, result.billingCycle)
        assertNotNull(result.dueDateMillis)
    }

    @Test
    fun parsesPreDebitMandateAsSubscription() {
        val result = OnDeviceTransactionParser.parse(
            rawText = "Pre-debit notification: Your Netflix Standard UPI AutoPay mandate of Rs 649.00 will be debited on 02 Dec 2026.",
            sender = "AX-HDFCBK",
            sourceType = SourceType.SMS
        )
        assertNotNull(result)
        assertEquals("Netflix Standard", result!!.title)
        assertEquals(DueCategory.SUBSCRIPTION, result.category)
        assertEquals(649.0, result.amount, 0.01)
    }

    @Test
    fun parsesCashOnDeliveryOrder() {
        val result = OnDeviceTransactionParser.parse(
            rawText = "Out for delivery: Your Amazon order #402-9918273 is arriving today. Please keep ₹1,299.00 ready for Cash on Delivery (COD).",
            sender = "VM-AMAZON",
            sourceType = SourceType.SMS
        )
        assertNotNull(result)
        assertEquals("Amazon COD Order", result!!.title)
        assertEquals(DueCategory.COD, result.category)
        assertEquals(1299.0, result.amount, 0.01)
        assertEquals(BillingCycle.ONE_TIME, result.billingCycle)
        assertNotNull(result.dueDateMillis)
    }

    @Test
    fun parsesCreditCardBillAndUtilityBillDue() {
        val cc = OnDeviceTransactionParser.parse(
            rawText = "HDFC Credit Card statement generated. Total due: Rs 18,450.50. Minimum due: Rs 920.00. Due date: 05 Dec 2026.",
            sender = "alerts@hdfcbank.net",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(cc)
        assertEquals("HDFC Credit Card", cc!!.title)
        assertEquals(DueCategory.BILL, cc.category)
        assertEquals(18450.50, cc.amount, 0.01)
        assertNotNull(cc.dueDateMillis)

        val power = OnDeviceTransactionParser.parse(
            rawText = "BESCOM Electricity Bill of Rs 1,420.00 is due on 30 Nov 2026. Pay before due date.",
            sender = "JD-BESCOM",
            sourceType = SourceType.SMS
        )
        assertNotNull(power)
        assertEquals("BESCOM", power!!.title)
        assertEquals(DueCategory.BILL, power.category)
        assertEquals(1420.0, power.amount, 0.01)
    }

    @Test
    fun rejectsMarketingAndPromotionalMessages() {
        val promos = listOf(
            "Special Offer! Get Netflix starting at ₹149/month. Subscribe now!",
            "Upgrade to YouTube Premium for ₹129/mo and get 1 month free! Limited time offer.",
            "Enjoy 3 months of Spotify Premium at Rs 119. Offer valid till 30 Nov.",
            "Your Amazon Prime membership is waiting! Join now at ₹299/month.",
            "Pay your credit card bill via CRED and win ₹1000 cashback! T&C apply.",
            "HDFC Bank: Pre-approved personal loan up to ₹5,00,000! EMI starting ₹2,199/mo. Apply now.",
            "Get flat ₹200 off on your JioFiber bill payment today! Use code PAY200.",
            "Activate UPI AutoPay on your Airtel Postpaid & get ₹50 cashback.",
            "Airtel 5G unlimited plans starting at Rs 299/month. Recharge now!",
            "Flash Sale! Save ₹1,500 on SonyLIV annual subscription. Claim offer."
        )

        promos.forEach { msg ->
            assertNull("Expected promo to be rejected: $msg", OnDeviceTransactionParser.parse(
                rawText = msg,
                sender = "VM-PROMO",
                sourceType = SourceType.SMS
            ))
        }
    }

    @Test
    fun rejectsOtpPastDebitsZeroDueAndDeliveredCod() {
        assertNull(
            OnDeviceTransactionParser.parse(
                rawText = "Use OTP 482910 for your Amazon payment of Rs 599. Do not share.",
                sender = "VM-AMAZON",
                sourceType = SourceType.SMS
            )
        )
        assertNull(
            OnDeviceTransactionParser.parse(
                rawText = "Your A/c XX1234 has been debited by Rs. 450.00 on 20 Nov at Swiggy.",
                sender = "AX-HDFCBK",
                sourceType = SourceType.SMS
            )
        )
        assertNull(
            OnDeviceTransactionParser.parse(
                rawText = "Thank you for your payment of Rs. 18,450.50 towards your HDFC Credit Card bill.",
                sender = "alerts@hdfcbank.net",
                sourceType = SourceType.GMAIL
            )
        )
        assertNull(
            OnDeviceTransactionParser.parse(
                rawText = "Your Amazon COD order #402-9918273 of ₹1,299.00 has been delivered. Thank you!",
                sender = "VM-AMAZON",
                sourceType = SourceType.SMS
            )
        )
        assertNull(
            OnDeviceTransactionParser.parse(
                rawText = "HDFC Credit Card statement generated. Total due: Rs 0.00. Due date: 05 Dec 2026.",
                sender = "alerts@hdfcbank.net",
                sourceType = SourceType.GMAIL
            )
        )
    }

    @Test
    fun usesAppDisplayNameForUnlistedNotificationMerchant() {
        val result = OnDeviceTransactionParser.parse(
            rawText = "Your monthly membership plan renews tomorrow for $12.99.",
            sender = "Renewal notice",
            sourceType = SourceType.NOTIFICATION,
            appDisplayName = "CrunchyStream"
        )
        assertNotNull(result)
        assertEquals("CrunchyStream", result!!.title)
        assertEquals(DueCategory.SUBSCRIPTION, result.category)
        assertEquals(12.99, result.amount, 0.01)
        assertEquals("$", result.currencySymbol)
    }

    @Test
    fun parsesSharedGmailBillingEmailEvenWithUnsubscribeFooter() {
        val sharedEmail = """
            Your Spotify Duo plan will auto-renew on 15 Dec 2026
            Amount: ₹149.00 per month
            Manage your subscription anytime. To unsubscribe from billing alerts, click here.
        """.trimIndent()
        val result = OnDeviceTransactionParser.parse(
            rawText = sharedEmail,
            sender = "Shared Email",
            sourceType = SourceType.SHARE
        )
        assertNotNull(result)
        assertEquals("Spotify Duo", result!!.title)
        assertEquals(DueCategory.SUBSCRIPTION, result.category)
        assertEquals(149.0, result.amount, 0.01)
        assertEquals(SourceType.SHARE, result.sourceType)
    }

    @Test
    fun ignoresRandomNumbersAndPicksExactPaymentDueInLongEmail() {
        val longBankEmail = """
            Dear Customer,
            Thank you for checking your 2026 statements and recent orders 40219.
            Available Credit Limit: ₹2,50,000.00
            Reward Points worth ₹1,200.00
            Statement generated for HDFC Credit Card ending 4421.
            Minimum Amount Due: ₹920.00
            Total Amount Due: ₹18,450.50
            Due Date: 05 Dec 2026
            View details at https://example.com/bill?id=998812&rs=5000
        """.trimIndent()

        val result = OnDeviceTransactionParser.parse(
            rawText = longBankEmail,
            sender = "alerts@hdfcbank.net · user@gmail.com",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(result)
        assertEquals("HDFC Credit Card", result!!.title)
        assertEquals(DueCategory.BILL, result.category)
        assertEquals(18450.50, result.amount, 0.01)
    }

    @Test
    fun rejectsEmailWithOnlyNonPaymentNumbersLikeOrdersOrLimits() {
        val bogusEmail = """
            Your e-mandate reference 99812 has been updated across orders 40219 and customers 2026.
            Available Credit Limit: ₹1,50,000.00
        """.trimIndent()

        assertNull(
            OnDeviceTransactionParser.parse(
                rawText = bogusEmail,
                sender = "info@example.com",
                sourceType = SourceType.GMAIL
            )
        )
    }

    @Test
    fun parsesLongEmailWithPayBeforeAndNoStrongCue() {
        val longAirtelEmail = """
            Dear Customer,
            Your Airtel Postpaid bill for mobile number 98xxxxxx10 for the billing cycle Nov 2026 has been generated and is ready to view.
            Please pay Rs. 589.00 before 05-Dec-2026 to continue uninterrupted voice and 5G data services without any late payment charges.
            Thank you for choosing Airtel. T&C apply.
        """.trimIndent()

        val result = OnDeviceTransactionParser.parse(
            rawText = longAirtelEmail,
            sender = "ebill@airtel.com · user@gmail.com",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(result)
        assertEquals("Airtel", result!!.title)
        assertEquals(DueCategory.BILL, result.category)
        assertEquals(589.0, result.amount, 0.01)
        assertNotNull(result.dueDateMillis)
    }

    @Test
    fun parsesBankSmsAbbreviationsWithPreviousPaymentAndFooter() {
        val sms = "HDFC Bank Credit Card xx1234: Thank you for your payment of Rs 5,000. Total Amt Due: INR 15,430.00, Min Amt Due: INR 775.00. Due Date: Dec 05, 2026. Pay via PayZapp for cashback. T&C apply."
        val result = OnDeviceTransactionParser.parse(
            rawText = sms,
            sender = "AX-HDFCBK-S",
            sourceType = SourceType.SMS
        )
        assertNotNull(result)
        assertEquals("HDFC Bank", result!!.title)
        assertEquals(DueCategory.BILL, result.category)
        assertEquals(15430.0, result.amount, 0.01)
        assertNotNull(result.dueDateMillis)
    }

    @Test
    fun parsesTableCellAmountWithoutCurrencySymbolAndShortDueSms() {
        val tableEmail = """
            BESCOM Monthly Electricity Statement
            Account ID: 88291044
            Total Amount Due (INR)
            1,450.00
            Due Date: 08-Dec-2026
        """.trimIndent()

        val tableResult = OnDeviceTransactionParser.parse(
            rawText = tableEmail,
            sender = "alerts@bescom.co.in",
            sourceType = SourceType.GMAIL
        )
        assertNotNull(tableResult)
        assertEquals("BESCOM", tableResult!!.title)
        assertEquals(DueCategory.BILL, tableResult.category)
        assertEquals(1450.0, tableResult.amount, 0.01)
        assertNotNull(tableResult.dueDateMillis)

        val shortSms = OnDeviceTransactionParser.parse(
            rawText = "Airtel Bill: Rs 599 due 5th Dec",
            sender = "VM-AIRTEL-S",
            sourceType = SourceType.SMS
        )
        assertNotNull(shortSms)
        assertEquals("Airtel", shortSms!!.title)
        assertEquals(DueCategory.BILL, shortSms.category)
        assertEquals(599.0, shortSms.amount, 0.01)
        assertNotNull(shortSms.dueDateMillis)
    }
}
