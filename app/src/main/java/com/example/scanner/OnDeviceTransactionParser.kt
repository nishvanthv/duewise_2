package com.example.scanner

import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.data.model.ParsedTransactionCandidate
import com.example.data.model.SourceType
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.regex.Pattern

object OnDeviceTransactionParser {

    const val PARSER_VERSION = 5

    private val genericMessagingApps = setOf(
        "gmail", "outlook", "microsoft outlook", "yahoo mail", "spark", "proton mail",
        "thunderbird", "blue mail", "aqua mail", "mail", "email", "messages",
        "google messages", "samsung messages", "sms organizer", "truecaller"
    )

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
    private val inSentence = """(?:[^.!?\n]|Rs\.|\.(?=\d))"""

    // Bounded local patterns so long emails don't match unrelated words across paragraphs
    private val confirmedSubscriptionRegex = Regex(
        """\b(will auto-?renew|auto-?renews?\s+(?:on|today|tomorrow|soon|in\s+\d+\s+days?)|will renew|renews?\s+(?:on|today|tomorrow|soon|in\s+\d+\s+days?)|renewing\s+on|will be charged|will be debited|will be deducted|upcoming\s+(?:auto-?debit|autopay|mandate|renewal|subscription|charge)|pre-?debit\s+notification|e-?mandate$inSentence{0,85}\b(?:scheduled|debit|debited|deducted|execute|upcoming|due)|upi autopay$inSentence{0,85}\b(?:scheduled|debit|debited|deducted|upcoming|due)|auto-?pay$inSentence{0,85}\b(?:scheduled|debit|debited|deducted|upcoming|due)|next billing(?:\s+date)?|next payment(?:\s+date)?|renewal due|subscription$inSentence{0,85}\b(?:renews|renewing|due on|due by|will be billed|expiring on|expires on|will end)|membership$inSentence{0,85}\b(?:renews|renewing|due on|due by|expiring on|expires on)|recurring payment$inSentence{0,85}\b(?:scheduled|due))\b""",
        RegexOption.IGNORE_CASE
    )

    private val confirmedBillDueRegex = Regex(
        """\b(total\s+(?:amt|amount)\s+due|tot(?:al)?\s+due|amt\s+due|amount\s+due|payment\s+due|minimum\s+(?:amt|amount\s+)?due|outstanding\s+(?:amt|amount|balance)\s+due|total\s+outstanding|balance\s+due|(?:total|net|amount)\s+payable|last\s+date\s*(?:to\s+pay|for\s+payment|of\s+payment)?\s*[:\-]?\s*(?:\d+|[A-Za-z]{3,9}\s+\d+)|payable\s+(?:on|by|before)|(?:pay|payable)\s+(?:on\s+or\s+)?(?:by|before)\s+(?:\d+|today|tomorrow|[A-Za-z]{3,9}\s+\d+)|due\s+(?:on|by|date|dt\.?)\s*[:\-]?\s*(?:\d+|today|tomorrow|[A-Za-z]{3,9}\s+\d+)|due\s*[:\-]\s*(?:\d+|today|tomorrow|[A-Za-z]{3,9}\s+\d+)|due\s+(?:\d{1,2}[-/]\d{1,2}|\d{1,2}(?:st|nd|rd|th)?[\s-]+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)|(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*[\s-]+\d{1,2})|(?:bill|invoice|statement|emi)\s+due|upcoming\s+(?:bill|payment|emi|due|installment|premium)|(?:bill|payment)\s+(?:reminder|alert)|(?:bill|statement|invoice|emi|installment|premium|rent|maintenance)\b$inSentence{0,95}\b(?:is\s+due|is\s+ready|is\s+pending|has\s+been\s+generated|generated|is\s+overdue|overdue|due\s+in\s+\d+\s+days?|due\s+soon|due\s+today|due\s+tomorrow|will\s+be\s+deducted|will\s+be\s+debited|scheduled\s+(?:on|for))|(?:emi|installment|premium|invoice|postpaid|broadband|electricity|power|water|gas|wifi|internet|mobile|rent|loan|pay later|credit card)\b$inSentence{0,95}\b(?:is\s+due|due\s+on|due\s+by|due\s+date|amount\s+due|amt\s+due|total\s+due|payable|pay\s+before|pay\s+by)|(?:bill|statement|invoice|emi|card|loan|rent|premium|policy|electricity|power|water|gas|broadband|postpaid|wifi|internet|mobile|fee|dues|payment|amount|₹|rs\.?|inr|\$|€|£)$inSentence{0,75}\bis\s+due\b|auto-?debit$inSentence{0,75}\b(?:scheduled|will\s+be\s+debited|will\s+be\s+deducted)|pre-?debit\s+notification)\b""",
        RegexOption.IGNORE_CASE
    )

    private val knownSubscriptions = listOf(
        "Netflix", "Spotify", "YouTube Premium", "YouTube Music", "Amazon Prime", "Prime Video",
        "Apple One", "Apple Music", "Apple TV+", "iCloud+", "iCloud", "Google One", "Google Play",
        "Disney+ Hotstar", "Hotstar", "Disney+", "ChatGPT", "OpenAI", "Claude", "Gemini",
        "Adobe", "Canva", "Notion", "Figma", "Microsoft 365", "Office 365", "Xbox Game Pass",
        "PlayStation Plus", "Audible", "Dropbox", "Crunchyroll", "LinkedIn Premium",
        "Swiggy One", "Zomato Gold", "Cult.fit", "SonyLIV", "Zee5", "JioCinema", "Prime"
    )

    private val knownBillers = listOf(
        "HDFC Bank", "HDFC Credit Card", "ICICI Bank", "ICICI Credit Card", "SBI Card",
        "Axis Bank", "Kotak", "American Express", "Amex", "Citi", "HSBC", "IDFC First",
        "OneCard", "Simpl", "LazyPay", "Amazon Pay Later", "Flipkart Pay Later",
        "Airtel", "JioFiber", "Jio", "Vi Postpaid", "ACT Fibernet", "BSNL",
        "BESCOM", "Tata Power", "Adani Electricity", "MSEDCL", "LIC", "Bajaj Finserv"
    )

    private val knownMerchants = listOf(
        "Amazon", "Flipkart", "Myntra", "Meesho", "Ajio", "Nykaa", "Swiggy", "Zomato",
        "Blinkit", "Zepto", "BigBasket", "JioMart", "Tata Cliq", "Croma", "Reliance Digital",
        "Delhivery", "Blue Dart", "Ekart", "Xpressbees", "Ecom Express", "Shadowfax", "DTDC"
    )

    private val planModifiers = listOf(
        "Duo", "Family", "Individual", "Student", "Standard", "Premium", "Basic",
        "Mobile", "Pro", "Plus", "Ultra", "One", "Gold", "Black", "Annual", "Monthly",
        "100GB", "200GB", "2TB", "50GB"
    )

    // Strict boundaries on alphabetic currency codes so words like "orders 402" never match "rs 402"
    private val amountPattern = Pattern.compile(
        """(?i)(?:(₹|\$|€|£|(?<![A-Za-z])(?:Rs\.?|INR|USD|EUR|GBP|Rupees)(?![A-Za-z]))\s*[:\-]?\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)(?![%A-Za-z0-9]))|(?:(?<![A-Za-z0-9#])([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)\s*(₹|\$|€|£|INR|USD|EUR|GBP|Rs\.?)(?![A-Za-z0-9]))"""
    )

    // Used ONLY when no explicit currency symbol exists (e.g. "Total Amount Due (INR): 1,450.00" or HTML image rupee icons)
    private val labeledCurrencyLessAmountPattern = Pattern.compile(
        """(?i)\b(?:total\s+(?:amt|amount)\s+due|tot(?:al)?\s+due|amt\s+due|amount\s+due|net\s+payable|total\s+payable|amount\s+payable|bill\s+amount|current\s+bill|emi\s+amount|renewal\s+amount|payment\s+due|total\s+outstanding|outstanding\s+(?:amount|balance)|balance\s+due)\s*(?:\([^)\n]{1,12}\))?\s*[:\-]?\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)(?![%A-Za-z0-9])"""
    )

    private val orderIdRegex = Regex("""(?i)(?:order|ord|awb|inv|invoice)\s*(?:no\.?|number|id|#|:)?\s*([A-Z0-9-]{5,18})""")

    private val strongPayableCueRegex = Regex(
        """\b(total\s+(?:amt|amount)\s+due|tot(?:al)?\s+due|amt\s+due|amount\s+due|total\s+payable|net\s+payable|amount\s+payable|amount\s+to\s+be\s+paid|total\s+outstanding|balance\s+due|payable\s+on\s+delivery|cash\s+on\s+delivery|pay\s+on\s+delivery|cod\s+amount|collect\s+on\s+delivery|keep\s+[^.\n]{0,24}\bready)\b""",
        RegexOption.IGNORE_CASE
    )

    private val mediumPaymentCueRegex = Regex(
        """\b(renewal\s+amount|auto-?renew|will\s+auto-?renew|will\s+be\s+charged|will\s+be\s+debited|will\s+be\s+deducted|will\s+be\s+auto-?debited|emi\s+amount|installment\s+amount|grand\s+total|order\s+total|invoice\s+total|bill\s+amount|current\s+bill|total\s+bill|bill\s+of|statement\s+of|emi\s+of|payment\s+due|due\s+amount|is\s+due|due\s+on|due\s+by|due\s+date|pay\s+by|pay\s+before|please\s+pay|auto-?debit|autopay|e-?mandate|mandate|billed\s+for|subscription\s+of|plan\s+of|outstanding\s*:|balance\s*:|bill\s*:|emi\s*:|total\s*:|amount\s*:|payable\s*:|due\s*:)\b""",
        RegexOption.IGNORE_CASE
    )

    private val nonPaymentNumberCueRegex = Regex(
        """\b(credit\s+limit|available\s+limit|available\s+credit|cash\s+limit|total\s+limit|available\s+balance|closing\s+balance|reward\s+points?|points?\s+(?:worth|balance)|cashback|save\s+up\s+to|discount\s+of|up\s+to|cover\s+of|sum\s+assured|pre-?approved|loan\s+up\s+to|order\s*(?:id|no\.?|number|#)|invoice\s*(?:id|no\.?|number|#)|ref(?:erence)?\s*(?:id|no\.?|number|#)|utr|tracking|awb|card\s+ending|a/c\s*(?:no\.?|ending)?|account\s*(?:no\.?|number)|customer\s*id|gstin|folio)\b""",
        RegexOption.IGNORE_CASE
    )

    private val secondaryChargeCueRegex = Regex(
        """\b(minimum\s+(?:amt|amount\s+)?due|min\.?\s+(?:amt\.?\s+)?due|minimum\s+due|late\s+fee|penalty|interest\s+charges?|processing\s+fee)\b""",
        RegexOption.IGNORE_CASE
    )

    private data class ScoredAmountCandidate(
        val amount: Double,
        val currencySymbol: String,
        val score: Int,
        val startIndex: Int,
        val endIndex: Int
    )

    fun parse(
        rawText: String,
        sender: String,
        sourceType: SourceType,
        appDisplayName: String? = null,
        referenceTimeMillis: Long = System.currentTimeMillis(),
        defaultCurrency: String = "₹",
        externalMessageId: String? = null
    ): ParsedTransactionCandidate? {
        val structuredText = prepareStructuredText(rawText)
        val flatText = structuredText.replace(Regex("""\s+"""), " ").trim()
        if (flatText.length < 14) return null

        // 1. Always reject OTP / verification noise
        if (otpNoiseRegex.containsMatchIn(flatText)) return null

        val hasStrongAnchor = strongObligationAnchorRegex.containsMatchIn(flatText)
        if (hardPromoRegex.containsMatchIn(flatText) && (flatText.length <= 320 || !hasStrongAnchor)) {
            return null
        }

        val hasFutureOverride = futureRenewalOrDueOverrideRegex.containsMatchIn(flatText)
        if (pastOrSettledRegex.containsMatchIn(flatText) && !hasFutureOverride) {
            return null
        }

        // 2. Classify strictly based on verified obligation signals
        val category = classifyCategory(flatText) ?: return null

        // Reject marketing pitches that use soft promo hooks without an authentic billing/due anchor
        if (softPromoRegex.containsMatchIn(flatText) && !hasStrongAnchor) {
            return null
        }

        // 3. Extract positive non-zero payment amount using sentence-aware context scoring
        val bestAmount = extractBestAmountCandidate(structuredText, defaultCurrency) ?: return null
        if (bestAmount.amount <= 0.0) return null

        val title = extractTitle(
            text = flatText,
            sender = sender,
            sourceType = sourceType,
            appDisplayName = appDisplayName,
            category = category
        )

        val dueDateMillis = extractDueDateMillis(flatText, referenceTimeMillis, category)
        val billingCycle = inferBillingCycle(flatText, category)
        val fingerprint = buildFingerprint(
            category = category,
            title = title,
            amount = bestAmount.amount,
            dueDateMillis = dueDateMillis,
            text = flatText,
            externalMessageId = externalMessageId
        )

        val focusedSnippet = extractFocusedSnippet(
            structuredText = structuredText,
            matchStart = bestAmount.startIndex,
            matchEnd = bestAmount.endIndex
        )

        val referenceKeys = PaymentDeduplicator.extractReferenceKeys(flatText)

        return ParsedTransactionCandidate(
            title = title,
            amount = bestAmount.amount,
            currencySymbol = bestAmount.currencySymbol,
            category = category,
            dueDateMillis = dueDateMillis,
            billingCycle = billingCycle,
            sourceType = sourceType,
            sourceSender = sender.ifBlank { appDisplayName.orEmpty() },
            rawSnippet = focusedSnippet,
            sourceFingerprint = fingerprint,
            referenceKeys = referenceKeys,
            messageTimeMillis = referenceTimeMillis
        )
    }

    private fun prepareStructuredText(rawText: String): String {
        return rawText
            .replace(Regex("""[\u200B-\u200D\uFEFF\uFFFC]"""), "")
            .replace(Regex("""https?://\S+""", RegexOption.IGNORE_CASE), " ")
            .replace("\r\n", "\n")
            .replace(Regex("""[ \t\u00A0]+"""), " ")
            .replace(Regex(""" *\n *"""), "\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    private fun classifyCategory(text: String): DueCategory? {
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

    private fun extractBestAmountCandidate(
        structuredText: String,
        defaultCurrency: String
    ): ScoredAmountCandidate? {
        val matcher = amountPattern.matcher(structuredText)
        val candidates = mutableListOf<ScoredAmountCandidate>()

        while (matcher.find()) {
            val rawCurrency = matcher.group(1) ?: matcher.group(4) ?: defaultCurrency
            val rawNumber = (matcher.group(2) ?: matcher.group(3))?.replace(",", "") ?: continue
            val value = rawNumber.toDoubleOrNull() ?: continue
            if (value <= 0.0 || value > 5_000_000.0) continue

            val symbol = normalizeCurrency(rawCurrency)
            candidates.add(scoreCandidate(structuredText, value, symbol, matcher.start(), matcher.end()))
        }

        val positiveCandidates = candidates.filter { it.score > 0 }
        if (positiveCandidates.isNotEmpty()) {
            return positiveCandidates.maxWithOrNull(
                compareBy<ScoredAmountCandidate> { it.score }.thenBy { it.startIndex }
            )
        }

        // Fallback for bills where ₹/INR icon was stripped in HTML and only an explicit payable label precedes the number
        if (candidates.isEmpty()) {
            val fallbackMatcher = labeledCurrencyLessAmountPattern.matcher(structuredText)
            val fallbackCandidates = mutableListOf<ScoredAmountCandidate>()
            while (fallbackMatcher.find()) {
                val rawNumber = fallbackMatcher.group(1)?.replace(",", "") ?: continue
                val value = rawNumber.toDoubleOrNull() ?: continue
                if (value <= 0.0 || value > 5_000_000.0) continue
                fallbackCandidates.add(
                    scoreCandidate(
                        structuredText = structuredText,
                        value = value,
                        symbol = defaultCurrency,
                        startIdx = fallbackMatcher.start(1),
                        endIdx = fallbackMatcher.end(1)
                    )
                )
            }
            return fallbackCandidates
                .filter { it.score > 0 }
                .maxWithOrNull(compareBy<ScoredAmountCandidate> { it.score }.thenBy { it.startIndex })
        }

        return null
    }

    private fun scoreCandidate(
        structuredText: String,
        value: Double,
        symbol: String,
        startIdx: Int,
        endIdx: Int
    ): ScoredAmountCandidate {
        val sentenceStart = findSentenceBoundaryBefore(structuredText, startIdx)
        val sentenceEnd = findSentenceBoundaryAfter(structuredText, endIdx)

        val beforeInSentence = structuredText.substring(maxOf(sentenceStart, startIdx - 90), startIdx)
        val afterInSentence = structuredText.substring(endIdx, minOf(sentenceEnd, endIdx + 60))
        val sentenceContext = "$beforeInSentence $afterInSentence"

        val immediateLabel = structuredText.substring(maxOf(sentenceStart, startIdx - 48), startIdx)

        var score = 1
        var matchedCueInSentence = false

        if (strongPayableCueRegex.containsMatchIn(sentenceContext)) {
            score += 12
            matchedCueInSentence = true
        }
        if (mediumPaymentCueRegex.containsMatchIn(sentenceContext)) {
            score += 7
            matchedCueInSentence = true
        }

        // Handle HTML table labels placed on the immediately preceding line (e.g. "Total Amount Due\n₹1,450.00")
        if (!matchedCueInSentence && startIdx > 0) {
            val prevLineWindow = structuredText.substring((startIdx - 90).coerceAtLeast(0), startIdx)
            val hasImmediateNonPayment = nonPaymentNumberCueRegex.containsMatchIn(prevLineWindow.takeLast(50)) ||
                secondaryChargeCueRegex.containsMatchIn(prevLineWindow.takeLast(50))
            if (!hasImmediateNonPayment) {
                when {
                    strongPayableCueRegex.containsMatchIn(prevLineWindow) -> score += 8
                    mediumPaymentCueRegex.containsMatchIn(prevLineWindow) -> score += 5
                }
            }
        }

        if (immediateLabel.trim().endsWith(":") || immediateLabel.trim().endsWith("of", ignoreCase = true)) {
            score += 2
        }

        if (nonPaymentNumberCueRegex.containsMatchIn(immediateLabel)) {
            score -= 14
        }

        if (secondaryChargeCueRegex.containsMatchIn(immediateLabel)) {
            score -= 10
        }

        return ScoredAmountCandidate(
            amount = value,
            currencySymbol = symbol,
            score = score,
            startIndex = startIdx,
            endIndex = endIdx
        )
    }

    private fun findSentenceBoundaryBefore(text: String, pos: Int): Int {
        var i = (pos - 1).coerceAtMost(text.length - 1)
        while (i >= 0) {
            val c = text[i]
            if (c == '\n' || c == ';') return i + 1
            if (c == '.' && i + 1 < text.length && text[i + 1].isWhitespace()) {
                val prefix = text.substring((i - 3).coerceAtLeast(0), i + 1)
                if (!prefix.endsWith("Rs.", ignoreCase = true)) {
                    return i + 1
                }
            }
            i--
        }
        return 0
    }

    private fun findSentenceBoundaryAfter(text: String, pos: Int): Int {
        var i = pos.coerceAtLeast(0)
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' || c == ';') return i
            if (c == '.' && (i == text.length - 1 || text[i + 1].isWhitespace())) {
                return i
            }
            i++
        }
        return text.length
    }

    private fun extractFocusedSnippet(
        structuredText: String,
        matchStart: Int,
        matchEnd: Int
    ): String {
        val snippetStart = (matchStart - 130).coerceAtLeast(0)
        val snippetEnd = (matchEnd + 150).coerceAtMost(structuredText.length)
        val excerpt = structuredText.substring(snippetStart, snippetEnd)
            .replace(Regex("""\s+"""), " ")
            .trim()
        return if (excerpt.length >= 24) excerpt.take(280) else structuredText.replace(Regex("""\s+"""), " ").trim().take(280)
    }

    private fun normalizeCurrency(raw: String): String {
        return when (raw.trim().uppercase(Locale.ROOT).removeSuffix(".")) {
            "₹", "RS", "INR", "RUPEES" -> "₹"
            "$", "USD" -> "$"
            "€", "EUR" -> "€"
            "£", "GBP" -> "£"
            else -> "₹"
        }
    }

    private fun extractTitle(
        text: String,
        sender: String,
        sourceType: SourceType,
        appDisplayName: String?,
        category: DueCategory
    ): String {
        val brandList = when (category) {
            DueCategory.SUBSCRIPTION -> knownSubscriptions + knownMerchants
            DueCategory.COD -> knownMerchants + knownBillers
            DueCategory.BILL -> knownBillers + knownMerchants
        }

        val matchedBrand = brandList.firstOrNull { containsWord(text, it) }
        if (matchedBrand != null) {
            val modifier = if (category == DueCategory.SUBSCRIPTION) {
                planModifiers.firstOrNull { mod ->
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
            if (normalizedApp !in genericMessagingApps) {
                return if (category == DueCategory.COD) "${appDisplayName.trim()} COD Order" else appDisplayName.trim()
            }
        }

        val phraseMatch = Regex(
            """(?i)(?:your|for|from)\s+([A-Z][A-Za-z0-9+&.\- ]{2,24}?)\s+(?:subscription|membership|plan|bill|statement|order|emi|renewal)"""
        ).find(text)?.groupValues?.getOrNull(1)?.trim()

        if (!phraseMatch.isNullOrBlank() && phraseMatch.length >= 2) {
            return if (category == DueCategory.COD) "$phraseMatch COD Order" else phraseMatch
        }

        val cleanedSender = cleanSenderName(sender)
        if (cleanedSender.isNotBlank()) {
            return if (category == DueCategory.COD) "$cleanedSender COD Order" else cleanedSender
        }

        return when (category) {
            DueCategory.SUBSCRIPTION -> "Active Subscription"
            DueCategory.COD -> "Cash on Delivery Order"
            DueCategory.BILL -> "Upcoming Payment"
        }
    }

    private fun cleanSenderName(sender: String): String {
        val trimmed = sender.trim()
        if (trimmed.isBlank()) return ""

        val displayPart = trimmed.substringBefore("<").substringBefore("·").trim().removeSurrounding("\"")
        if (displayPart.isNotBlank() && !displayPart.contains("@") && displayPart.length <= 32) {
            val strippedDlt = displayPart
                .replace(Regex("""^[A-Za-z0-9]{2}-"""), "")
                .replace(Regex("""-[STPG]$""", RegexOption.IGNORE_CASE), "")
            if (strippedDlt.any { it.isLetter() }) return strippedDlt
        }

        if (trimmed.contains("@")) {
            val domain = trimmed.substringAfter("@").substringBefore(">").substringBefore(".")
            if (domain.isNotBlank() && domain !in setOf("gmail", "yahoo", "outlook", "hotmail", "mail", "noreply")) {
                return domain.replaceFirstChar { it.uppercase() }
            }
        }

        val dltBody = trimmed.replace(Regex("""^[A-Za-z0-9]{2}-"""), "")
            .replace(Regex("""-[STPG]$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[^A-Za-z0-9 ]"""), " ")
            .trim()
        return if (dltBody.any { it.isLetter() } && dltBody.length in 2..28) dltBody else ""
    }

    private fun extractDueDateMillis(
        text: String,
        referenceTimeMillis: Long,
        category: DueCategory
    ): Long? {
        val normalizedText = text.replace(Regex("""\b(\d{1,2})(?:st|nd|rd|th)\b""", RegexOption.IGNORE_CASE), "$1")
        val lower = normalizedText.lowercase(Locale.ROOT)
        val cal = Calendar.getInstance().apply {
            timeInMillis = referenceTimeMillis
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        if (lower.contains("today") || lower.contains("arriving today") || lower.contains("out for delivery")) {
            return cal.timeInMillis
        }
        if (lower.contains("tomorrow") || lower.contains("arriving tomorrow")) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
            return cal.timeInMillis
        }
        Regex("""\bin\s+(\d{1,2})\s+days?\b""").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { days ->
            cal.add(Calendar.DAY_OF_YEAR, days)
            return cal.timeInMillis
        }

        val dateRegexes = listOf(
            Regex("""\b(\d{1,2}[\s-]+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*[\s-]+\d{2,4})\b""", RegexOption.IGNORE_CASE) to
                listOf("d MMM yyyy", "d MMMM yyyy", "d MMM yy", "d MMMM yy"),
            Regex("""\b((?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*[\s-]+\d{1,2},?[\s-]+\d{2,4})\b""", RegexOption.IGNORE_CASE) to
                listOf("MMM d, yyyy", "MMM d yyyy", "MMMM d, yyyy", "MMMM d yyyy", "MMM d yy"),
            Regex("""\b(\d{4}-\d{1,2}-\d{1,2})\b""") to listOf("yyyy-MM-dd"),
            Regex("""\b(\d{1,2}[/-]\d{1,2}[/-]\d{2,4})\b""") to listOf("dd/MM/yyyy", "dd-MM-yyyy", "dd/MM/yy", "dd-MM-yy"),
            Regex("""\b(\d{1,2}[\s-]+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*)\b""", RegexOption.IGNORE_CASE) to
                listOf("d MMM", "d MMMM"),
            Regex("""\b((?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*[\s-]+\d{1,2})\b""", RegexOption.IGNORE_CASE) to
                listOf("MMM d", "MMMM d")
        )

        val currentYear = cal.get(Calendar.YEAR)
        for ((regex, formats) in dateRegexes) {
            val rawMatch = regex.find(normalizedText)?.groupValues?.getOrNull(1) ?: continue
            val match = rawMatch
                .replace("Sept", "Sep", ignoreCase = true)
                .replace('-', ' ')
                .replace(Regex("""\s+"""), " ")
                .trim()
            for (fmt in formats) {
                val cleanFmt = fmt.replace('-', ' ')
                val parsed = runCatching {
                    SimpleDateFormat(cleanFmt, Locale.ENGLISH).apply { isLenient = false }.parse(match)
                }.getOrNull() ?: continue

                val parsedCal = Calendar.getInstance().apply {
                    time = parsed
                    if (!cleanFmt.contains("y")) {
                        set(Calendar.YEAR, currentYear)
                        if (timeInMillis < referenceTimeMillis - 30L * 24 * 60 * 60 * 1000) {
                            add(Calendar.YEAR, 1)
                        }
                    }
                    set(Calendar.HOUR_OF_DAY, 12)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                return parsedCal.timeInMillis
            }
        }

        return if (category == DueCategory.COD && lower.contains("dispatched")) {
            cal.add(Calendar.DAY_OF_YEAR, 2)
            cal.timeInMillis
        } else {
            null
        }
    }

    private fun inferBillingCycle(text: String, category: DueCategory): BillingCycle {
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

    private fun buildFingerprint(
        category: DueCategory,
        title: String,
        amount: Double,
        dueDateMillis: Long?,
        text: String,
        externalMessageId: String?
    ): String {
        val normalizedTitle = title.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]"""), "")
        val roundedAmount = (amount * 100).toLong()
        val orderRef = orderIdRegex.find(text)?.groupValues?.getOrNull(1)?.uppercase(Locale.ROOT)
        val dateBucket = dueDateMillis?.let { (it / (24L * 60 * 60 * 1000)).toString() }
            ?: orderRef
            ?: externalMessageId
            ?: "nodate"
        val raw = "${category.name}|$normalizedTitle|$roundedAmount|$dateBucket"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun containsWord(text: String, word: String): Boolean {
        return Regex("""(?i)(?<![A-Za-z0-9])${Regex.escape(word)}(?![A-Za-z0-9])""").containsMatchIn(text)
    }
}
