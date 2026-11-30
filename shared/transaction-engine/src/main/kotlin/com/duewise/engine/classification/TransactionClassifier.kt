package com.duewise.engine.classification

import com.duewise.engine.models.BillingCycle
import com.duewise.engine.models.DueCategory
import com.duewise.engine.models.SourceType
import com.duewise.engine.normalization.MerchantNormalizer
import com.duewise.engine.normalization.TextNormalizer
import java.util.Locale

object TransactionClassifier {

    private val otpNoiseRegex = Regex(
        """\b(otp|one[- ]time password|verification code|login code|auth code|security code|do not share)\b""",
        RegexOption.IGNORE_CASE
    )

    // Unambiguously promotional/spam hooks (win requires an actual prize/amount object)
    private val hardPromoRegex = Regex(
        """\b(special offer|limited[- ]time|limited period|offer valid|exclusive offer|grab now|avail now|claim now|claim your|start your trial|try free|get \d+ months? free|months? free|free trial available|\d+%\s*off|flat\s*(?:₹|rs\.?|inr|\$)\s*\d+|save\s*(?:₹|rs\.?|inr|\$)\s*\d+|coupon|voucher|promo code|use code|referral|refer\s*(?:&|and)\s*earn|invite friends|win\s+(?:up to|₹|rs\.?|\$|a\s+\w+|exciting|prizes?|cashback)|bumper|flash sale|mega sale|deals of the day|starting at|starting from|plans? starting|as low as|instant loan|zero joining fee|lifetime free)\b""",
        RegexOption.IGNORE_CASE
    )

    // Phrases that appear in marketing pitches AND occasionally in real billing footers/CTAs
    private val softPromoRegex = Regex(
        """\b(activate now|subscribe now|join now|join today|upgrade now|upgrade to|cashback|discount|earn\s+reward\s+points?|redeem\s+reward\s+points?|shop now|order now|buy now|pre-?approved|you are eligible|eligible for|personal loan|credit limit increase|apply now)\b""",
        RegexOption.IGNORE_CASE
    )

    // Strong confirmed statement / billing / mandate signals that override soft promo banners/footers
    private val strongObligationAnchorRegex = Regex(
        """\b(total\s+(?:amt|amount)\s+due|total\s+due|amount\s+due|amt\s+due|statement\s+(?:is\s+)?generated|bill\s+(?:is\s+)?generated|bill\b(?:[^.!?\n]|Rs\.|\.(?=\d)){0,65}\bgenerated|pre-?debit\s+notification|will\s+auto-?renew|auto-?renews?\s+on|will\s+be\s+(?:debited|charged|deducted)|cash\s+on\s+delivery|pay\s+on\s+delivery|payable\s+on\s+delivery|due\s+date\s*[:\-]|pay\s+(?:on\s+or\s+)?(?:by|before)\s+(?:\d+|today|tomorrow|[A-Za-z]{3,9}\s+\d+)|last\s+date\s*(?:to\s+pay|for\s+payment|of\s+payment)?\s*[:\-])\b""",
        RegexOption.IGNORE_CASE
    )

    private val pastOrSettledRegex = Regex(
        """\b(has been debited|debited by|debited from|spent on card|paid successfully|payment successful|thank you for your payment|thank you for paying|received your payment|recharged successfully|successfully paid|credited to|order delivered|has been delivered|delivered on|package delivered|cancelled|refunded|payment failed|transaction declined)\b""",
        RegexOption.IGNORE_CASE
    )

    private val futureRenewalOrDueOverrideRegex = Regex(
        """\b(next billing|next renewal|will auto-?renew|auto-?renews on|will be debited|will be charged|will be deducted|upcoming mandate|pre-?debit notification|remaining due|total\s+(?:amt|amount)\s+due|total\s+due|amount\s+due|amt\s+due|payment\s+due|due\s+date|due\s+on|due\s+by|pay\s+(?:on\s+or\s+)?(?:by|before)|payable\s+(?:on|by)|last\s+date|bill\s+(?:is\s+due|is\s+ready|is\s+pending|generated)|statement\s+(?:is\s+ready|generated)|cash\s+on\s+delivery)\b""",
        RegexOption.IGNORE_CASE
    )

    private val codRegex = Regex(
        """\b(cash on delivery|cash/upi on delivery|pay on delivery|pay via cash|payable on delivery|collect on delivery|amount to be paid on delivery|\bcod\b|pay at doorstep|keep\s*(?:₹|rs\.?|inr|\$)?\s*[0-9,.]+\s*ready)\b""",
        RegexOption.IGNORE_CASE
    )

    private val codSettledRegex = Regex(
        """\b(delivered|cancelled|canceled|returned|refunded)\b""",
        RegexOption.IGNORE_CASE
    )

    // Allows decimal numbers (1,420.00) and "Rs." within a sentence while stopping at sentence boundaries
    private const val IN_SENTENCE = """(?:[^.!?\n]|Rs\.|\.(?=\d))"""

    // Bounded local patterns so long emails don't match unrelated words across paragraphs
    private val confirmedSubscriptionRegex = Regex(
        """\b(will auto-?renew|auto-?renews?\s+(?:on|today|tomorrow|soon|in\s+\d+\s+days?)|will renew|renews?\s+(?:on|today|tomorrow|soon|in\s+\d+\s+days?)|renewing\s+on|will be charged|will be debited|will be deducted|upcoming\s+(?:auto-?debit|autopay|mandate|renewal|subscription|charge)|pre-?debit\s+notification|e-?mandate$IN_SENTENCE{0,85}\b(?:scheduled|debit|debited|deducted|execute|upcoming|due)|upi autopay$IN_SENTENCE{0,85}\b(?:scheduled|debit|debited|deducted|upcoming|due)|auto-?pay$IN_SENTENCE{0,85}\b(?:scheduled|debit|debited|deducted|upcoming|due)|next billing(?:\s+date)?|next payment(?:\s+date)?|renewal due|(?:subscription|membership)\s+renewal\b$IN_SENTENCE{0,85}\b(?:scheduled|due|will\s+be|on\s+\d|on\s+[A-Za-z]{3,9})|subscription$IN_SENTENCE{0,85}\b(?:renews|renewing|due on|due by|will be billed|expiring on|expires on|will end)|membership$IN_SENTENCE{0,85}\b(?:renews|renewing|due on|due by|expiring on|expires on)|recurring payment$IN_SENTENCE{0,85}\b(?:scheduled|due))\b""",
        RegexOption.IGNORE_CASE
    )

    private val confirmedBillDueRegex = Regex(
        """\b(total\s+(?:amt|amount)\s+due|tot(?:al)?\s+due|amt\s+due|amount\s+due|payment\s+due|minimum\s+(?:amt|amount\s+)?due|outstanding\s+(?:amt|amount|balance)\s+due|total\s+outstanding|balance\s+due|(?:total|net|amount)\s+payable|last\s+date\s*(?:to\s+pay|for\s+payment|of\s+payment)?\s*[:\-]?\s*(?:\d+|[A-Za-z]{3,9}\s+\d+)|payable\s+(?:on|by|before)|(?:pay|payable)\s+(?:on\s+or\s+)?(?:by|before)\s+(?:\d+|today|tomorrow|[A-Za-z]{3,9}\s+\d+)|due\s+(?:on|by|date|dt\.?)\s*[:\-]?\s*(?:\d+|today|tomorrow|[A-Za-z]{3,9}\s+\d+)|due\s*[:\-]\s*(?:\d+|today|tomorrow|[A-Za-z]{3,9}\s+\d+)|due\s+(?:\d{1,2}[-/]\d{1,2}|\d{1,2}(?:st|nd|rd|th)?[\s-]+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)|(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*[\s-]+\d{1,2})|(?:bill|invoice|statement|emi)\s+due|upcoming\s+(?:bill|payment|emi|due|installment|premium)|(?:bill|payment)\s+(?:reminder|alert)|(?:bill|statement|invoice|emi|installment|premium|rent|maintenance)\b$IN_SENTENCE{0,95}\b(?:is\s+due|is\s+ready|is\s+pending|has\s+been\s+generated|generated|is\s+overdue|overdue|due\s+in\s+\d+\s+days?|due\s+soon|due\s+today|due\s+tomorrow|will\s+be\s+deducted|will\s+be\s+debited|scheduled\s+(?:on|for))|(?:emi|installment|premium|invoice|postpaid|broadband|electricity|power|water|gas|wifi|internet|mobile|rent|loan|pay later|credit card)\b$IN_SENTENCE{0,95}\b(?:is\s+due|due\s+on|due\s+by|due\s+date|amount\s+due|amt\s+due|total\s+due|payable|pay\s+before|pay\s+by)|(?:bill|statement|invoice|emi|card|loan|rent|premium|policy|electricity|power|water|gas|broadband|postpaid|wifi|internet|mobile|fee|dues|payment|amount|₹|rs\.?|inr|\$|€|£)$IN_SENTENCE{0,75}\bis\s+due\b|auto-?debit$IN_SENTENCE{0,75}\b(?:scheduled|will\s+be\s+debited|will\s+be\s+deducted)|pre-?debit\s+notification)\b""",
        RegexOption.IGNORE_CASE
    )

    private val titlePhraseRegex = Regex(
        """(?i)(?:your|for|from)\s+([A-Z][A-Za-z0-9+&.\- ]{2,24}?)\s+(?:subscription|membership|plan|bill|statement|order|emi|renewal)"""
    )

    fun isOtpNoise(flatText: String): Boolean = otpNoiseRegex.containsMatchIn(flatText)

    fun hasStrongObligationAnchor(flatText: String): Boolean = strongObligationAnchorRegex.containsMatchIn(flatText)

    fun isHardPromoRejected(flatText: String, hasStrongAnchor: Boolean): Boolean {
        return hardPromoRegex.containsMatchIn(flatText) && (flatText.length <= 320 || !hasStrongAnchor)
    }

    fun isPastOrSettledRejected(flatText: String): Boolean {
        val hasFutureOverride = futureRenewalOrDueOverrideRegex.containsMatchIn(flatText)
        return pastOrSettledRegex.containsMatchIn(flatText) && !hasFutureOverride
    }

    fun isSoftPromoRejected(flatText: String, hasStrongAnchor: Boolean): Boolean {
        return softPromoRegex.containsMatchIn(flatText) && !hasStrongAnchor
    }

    fun classifyCategory(text: String): DueCategory? {
        val isCod = codRegex.containsMatchIn(text) && !codSettledRegex.containsMatchIn(text)
        if (isCod) return DueCategory.COD

        val hasConfirmedSub = confirmedSubscriptionRegex.containsMatchIn(text)
        val hasConfirmedBill = confirmedBillDueRegex.containsMatchIn(text)

        return when {
            hasConfirmedSub -> DueCategory.SUBSCRIPTION
            hasConfirmedBill -> DueCategory.BILL
            else -> null
        }
    }

    fun extractTitle(
        text: String,
        sender: String,
        sourceType: SourceType,
        appDisplayName: String?,
        category: DueCategory
    ): String {
        val brandList = when (category) {
            DueCategory.SUBSCRIPTION -> MerchantNormalizer.knownSubscriptions + MerchantNormalizer.knownMerchants
            DueCategory.COD -> MerchantNormalizer.knownMerchants + MerchantNormalizer.knownBillers
            DueCategory.BILL -> MerchantNormalizer.knownBillers + MerchantNormalizer.knownMerchants
        }

        val matchedBrand = brandList.firstOrNull { TextNormalizer.containsWord(text, it) }
        if (matchedBrand != null) {
            val modifier = if (category == DueCategory.SUBSCRIPTION) {
                MerchantNormalizer.planModifiers.firstOrNull { mod ->
                    Regex("""\b${Regex.escape(matchedBrand)}\s+${Regex.escape(mod)}\b""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(text)
                }
            } else null
            return when {
                modifier != null -> "$matchedBrand $modifier"
                category == DueCategory.COD && !matchedBrand.contains("COD", ignoreCase = true) -> "$matchedBrand COD Order"
                else -> matchedBrand
            }
        }

        if (sourceType == SourceType.NOTIFICATION && !appDisplayName.isNullOrBlank()) {
            val normalizedApp = appDisplayName.trim().lowercase(Locale.ROOT)
            if (normalizedApp !in MerchantNormalizer.genericMessagingApps) {
                return if (category == DueCategory.COD) "${appDisplayName.trim()} COD Order" else appDisplayName.trim()
            }
        }

        val phraseMatch = titlePhraseRegex.find(text)?.groupValues?.getOrNull(1)?.trim()
        if (!phraseMatch.isNullOrBlank() && phraseMatch.length >= 2) {
            return if (category == DueCategory.COD) "$phraseMatch COD Order" else phraseMatch
        }

        val cleanedSender = TextNormalizer.cleanSenderName(sender)
        if (cleanedSender.isNotBlank()) {
            return if (category == DueCategory.COD) "$cleanedSender COD Order" else cleanedSender
        }

        return when (category) {
            DueCategory.SUBSCRIPTION -> "Active Subscription"
            DueCategory.COD -> "Cash on Delivery Order"
            DueCategory.BILL -> "Upcoming Payment"
        }
    }

    fun inferBillingCycle(text: String, category: DueCategory): BillingCycle {
        if (category == DueCategory.COD) return BillingCycle.ONE_TIME
        val lower = text.lowercase(Locale.ROOT)
        return when {
            lower.contains("annual") || lower.contains("yearly") || lower.contains("/year") || lower.contains("per year") -> BillingCycle.YEARLY
            lower.contains("weekly") || lower.contains("/week") || lower.contains("per week") -> BillingCycle.WEEKLY
            lower.contains("monthly") || lower.contains("/month") || lower.contains("/mo") ||
                category == DueCategory.SUBSCRIPTION -> BillingCycle.MONTHLY
            else -> BillingCycle.ONE_TIME
        }
    }
}
