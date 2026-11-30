package com.duewise.engine.amount

import com.duewise.engine.normalization.TextNormalizer
import java.util.regex.Pattern

data class ScoredAmountCandidate(
    val amount: Double,
    val currencySymbol: String,
    val score: Int,
    val startIndex: Int,
    val endIndex: Int
)

object AmountExtractor {

    private const val MAX_EXTRACTED_AMOUNT = 5_000_000.0

    // Strict boundaries on alphabetic currency codes so words like "orders 402" never match "rs 402"
    private val amountPattern = Pattern.compile(
        """(?i)(?:(₹|\$|€|£|(?<![A-Za-z])(?:Rs\.?|INR|USD|EUR|GBP|Rupees)(?![A-Za-z]))\s*[:\-]?\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)(?![%A-Za-z0-9]))|(?:(?<![A-Za-z0-9#])([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)\s*(₹|\$|€|£|INR|USD|EUR|GBP|Rs\.?)(?![A-Za-z0-9]))"""
    )

    // Used ONLY when no explicit currency symbol exists (e.g. "Total Amount Due (INR): 1,450.00" or HTML image rupee icons)
    private val labeledCurrencyLessAmountPattern = Pattern.compile(
        """(?i)\b(?:total\s+(?:amt|amount)\s+due|tot(?:al)?\s+due|amt\s+due|amount\s+due|net\s+payable|total\s+payable|amount\s+payable|bill\s+amount|current\s+bill|emi\s+amount|renewal\s+amount|payment\s+due|total\s+outstanding|outstanding\s+(?:amount|balance)|balance\s+due)\s*(?:\([^)\n]{1,12}\))?\s*[:\-]?\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)(?![%A-Za-z0-9])"""
    )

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

    fun extractBestAmountCandidate(
        structuredText: String,
        defaultCurrency: String
    ): ScoredAmountCandidate? {
        val matcher = amountPattern.matcher(structuredText)
        val candidates = mutableListOf<ScoredAmountCandidate>()

        while (matcher.find()) {
            val rawCurrency = matcher.group(1) ?: matcher.group(4) ?: defaultCurrency
            val rawNumber = (matcher.group(2) ?: matcher.group(3))?.replace(",", "") ?: continue
            val value = rawNumber.toDoubleOrNull() ?: continue
            if (value <= 0.0 || value > MAX_EXTRACTED_AMOUNT) continue

            val symbol = TextNormalizer.normalizeCurrency(rawCurrency)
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
                if (value <= 0.0 || value > MAX_EXTRACTED_AMOUNT) continue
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

    fun scoreCandidate(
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

        val hasSeparatedRefIdBeforeOf = Regex(
            """\b(?:order|invoice|ref(?:erence)?|awb|tracking)\s*(?:id|no\.?|number|#)?\s*#?[A-Za-z0-9\-/]+\s+of\s+(?:₹|rs\.?|inr|\$|€|£)?\s*$""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(immediateLabel)

        if (!hasSeparatedRefIdBeforeOf && nonPaymentNumberCueRegex.containsMatchIn(immediateLabel)) {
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
}
