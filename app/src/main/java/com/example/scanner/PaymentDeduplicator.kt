package com.example.scanner

import com.example.data.model.DueCategory
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

data class ClubbablePayment(
    val title: String,
    val amount: Double,
    val currencySymbol: String,
    val category: DueCategory,
    val dueDateMillis: Long?,
    val sourceSender: String,
    val referenceKeys: Set<String>,
    val messageTimeMillis: Long
)

object PaymentDeduplicator {

    private const val DAY_MILLIS = 24L * 60 * 60 * 1000L

    private val transactionRefRegex = Regex(
        """(?i)\b(?:order|ord|shipment|tracking|awb|booking|package|invoice|inv|bill|statement|stmt|receipt|txn|transaction|utr|mandate|umrn|ref(?:erence)?)(?:\s*(?:no\.?|number|id|ref|code|is|#|:|=))+\s*([A-Z0-9][A-Z0-9-]{3,28})(?![A-Za-z0-9-])"""
    )

    private val accountRefRegex = Regex(
        """(?i)\b(?:card\s+ending(?:\s+in)?|ending\s+(?:with|in)|a/c\s*(?:no\.?|ending)?|account\s*(?:no\.?|number|id)|consumer\s*(?:no\.?|number|id)|policy\s*(?:no\.?|number)|loan\s*(?:no\.?|number|id|a/c)|ca\s*(?:no\.?|number))(?:\s*(?:no\.?|number|id|is|#|:|=|-))*\s*([A-Z0-9*X-]{4,20})(?![A-Za-z0-9-])"""
    )

    private val maskedAccountRegex = Regex("""(?i)\b[X*]{2,6}(\d{4})\b""")

    private val dateLikeTokenRegex = Regex(
        """(?i)^\d{1,2}[-/]\d{1,2}(?:[-/]\d{2,4})?$|^\d{4}[-/]\d{1,2}[-/]\d{1,2}$|^\d{1,2}[-/](?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*(?:[-/]\d{2,4})?$"""
    )

    private val genericEmailDomains = setOf(
        "gmail", "yahoo", "outlook", "hotmail", "icloud", "live", "msn",
        "proton", "protonmail", "mail", "ymail", "rediffmail", "aol"
    )

    private val genericSenderWords = setOf(
        "manualentry", "sharedemail", "pastedtext", "unknown", "noreply",
        "donotreply", "alerts", "alert", "info", "support", "notification",
        "notifications", "updates", "billing", "ebill", "mailer", "email",
        "bank", "card", "credit", "debit", "pay", "payment", "payments",
        "india", "online", "order", "orders", "bill", "bills", "statement",
        "monthly", "annual", "yearly", "weekly", "service", "services",
        "customer", "care", "upcoming", "subscription", "active", "cash",
        "delivery", "cod", "codorder", "postpaid", "electricity"
    )

    private val senderStemAliases = mapOf(
        "hdfcbk" to "hdfc",
        "hdfcbank" to "hdfc",
        "hdfccreditcard" to "hdfc",
        "icicib" to "icici",
        "icicibank" to "icici",
        "icicicreditcard" to "icici",
        "axisbk" to "axis",
        "axisbank" to "axis",
        "kotakb" to "kotak",
        "kotakbank" to "kotak",
        "sbicrd" to "sbi",
        "sbicard" to "sbi",
        "sbiinb" to "sbi",
        "idfcfirst" to "idfc",
        "idfcfirstbank" to "idfc",
        "amz" to "amazon",
        "amzn" to "amazon",
        "amazonpay" to "amazon",
        "amazonin" to "amazon",
        "flpkrt" to "flipkart",
        "flipkartpaylater" to "flipkart",
        "airtl" to "airtel",
        "airtelpayments" to "airtel",
        "ntflx" to "netflix",
        "sptfy" to "spotify",
        "jiofiber" to "jio",
        "tatapower" to "tatapower",
        "bescom" to "bescom",
        "msedcl" to "msedcl",
        "youtubepremium" to "youtube",
        "youtubemusic" to "youtube",
        "primevideo" to "amazonprime",
        "disneyhotstar" to "hotstar"
    )

    private val trailingNoiseTokens = listOf(
        "creditcard", "codorder", "postpaid", "electricity", "payments", "payment",
        "alerts", "alert", "noreply", "billing", "updates", "mailer", "support",
        "service", "services", "monthly", "annual", "yearly", "weekly",
        "individual", "standard", "premium", "family", "mobile", "student",
        "order", "bill", "bank", "india", "card", "plus", "duo", "pro", "one"
    )

    fun extractReferenceKeys(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        val refs = linkedSetOf<String>()

        transactionRefRegex.findAll(text).forEach { match ->
            val raw = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (isValidTransactionRef(raw)) {
                val normalized = normalizeRefToken(raw)
                if (normalized.length >= 5) {
                    refs.add("TX:$normalized")
                }
            }
        }

        accountRefRegex.findAll(text).forEach { match ->
            val raw = match.groupValues.getOrNull(1)?.trim().orEmpty()
            val digitsOnly = raw.filter { it.isDigit() }
            if (digitsOnly.length >= 3) {
                val normalized = if (raw.contains('*') || raw.contains('X', ignoreCase = true)) {
                    digitsOnly.takeLast(4)
                } else {
                    normalizeRefToken(raw)
                }
                if (normalized.length >= 3) {
                    refs.add("ACCT:$normalized")
                }
            }
        }

        maskedAccountRegex.findAll(text).forEach { match ->
            val digits = match.groupValues.getOrNull(1).orEmpty()
            if (digits.length == 4) {
                refs.add("ACCT:$digits")
            }
        }

        return refs
    }

    fun formatDisplayReferences(referenceKeys: Set<String>): String {
        val txRefs = referenceKeys
            .filter { it.startsWith("TX:") }
            .map { it.removePrefix("TX:") }
        val acctRefs = referenceKeys
            .filter { it.startsWith("ACCT:") }
            .map { "••••${it.removePrefix("ACCT:").takeLast(4)}" }
        return (txRefs + acctRefs).distinct().take(2).joinToString(" · ")
    }

    fun parseSerializedKeys(serialized: String): Set<String> {
        if (serialized.isBlank()) return emptySet()
        return serialized.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSet()
    }

    fun serializeKeys(keys: Set<String>): String {
        return keys.filter { it.isNotBlank() }.distinct().joinToString(",")
    }

    fun extractSenderKeys(sender: String, title: String): Set<String> {
        val keys = linkedSetOf<String>()

        val cleanedSender = sender.substringBefore("·").trim()
        if (cleanedSender.isNotBlank()) {
            // Email display name before "<"
            val displayPart = cleanedSender.substringBefore("<").trim().removeSurrounding("\"")
            if (displayPart.isNotBlank() && !displayPart.contains("@")) {
                addTokensForPhrase(displayPart, keys)
            }

            // Email domain (ignore common consumer domains)
            if (cleanedSender.contains("@")) {
                val afterAt = cleanedSender.substringAfter("@").substringBefore(">").lowercase(Locale.ROOT)
                val domainLabels = afterAt.split(".").filter {
                    it.isNotBlank() && it !in setOf("com", "in", "co", "net", "org", "io", "app", "uk", "us", "gov")
                }
                domainLabels.forEach { label ->
                    if (label !in genericEmailDomains && label !in genericSenderWords) {
                        addTokensForPhrase(label, keys)
                    }
                }
            }
        }

        if (title.isNotBlank()) {
            addTokensForPhrase(title, keys)
        }

        return keys
    }

    fun shouldClub(a: ClubbablePayment, b: ClubbablePayment): Boolean {
        val aTxRefs = a.referenceKeys.filter { it.startsWith("TX:") }.toSet()
        val bTxRefs = b.referenceKeys.filter { it.startsWith("TX:") }.toSet()
        val sharedTxRefs = aTxRefs intersect bTxRefs

        // 1. Repeated messages citing the exact same order, invoice, bill, tracking, or mandate reference ID
        if (sharedTxRefs.isNotEmpty()) {
            val dateA = a.dueDateMillis
            val dateB = b.dueDateMillis
            if (dateA == null || dateB == null || abs(dateA - dateB) <= 21 * DAY_MILLIS) {
                return true
            }
        }

        // If both explicitly carry distinct non-overlapping transaction/order/invoice IDs, keep them separate
        if (aTxRefs.isNotEmpty() && bTxRefs.isNotEmpty() && sharedTxRefs.isEmpty()) {
            return false
        }

        // 2. Same price value + same sender/merchant + same due date (or matching account ref / same-cycle reminder)
        val sameAmount = a.currencySymbol == b.currencySymbol &&
            (a.amount * 100.0).roundToLong() == (b.amount * 100.0).roundToLong()
        if (!sameAmount) return false

        val keysA = extractSenderKeys(a.sourceSender, a.title)
        val keysB = extractSenderKeys(b.sourceSender, b.title)
        val sameSender = sendersOverlap(keysA, keysB)
        if (!sameSender) return false

        val dateA = a.dueDateMillis
        val dateB = b.dueDateMillis
        if (dateA != null && dateB != null) {
            return isSameCalendarDay(dateA, dateB)
        }

        val aAcctRefs = a.referenceKeys.filter { it.startsWith("ACCT:") }.toSet()
        val bAcctRefs = b.referenceKeys.filter { it.startsWith("ACCT:") }.toSet()
        if ((aAcctRefs intersect bAcctRefs).isNotEmpty()) {
            return abs(a.messageTimeMillis - b.messageTimeMillis) <= 14 * DAY_MILLIS
        }

        // One or both messages didn't include a parsed due date, but same price, sender, and category within 10 days
        return a.category == b.category &&
            abs(a.messageTimeMillis - b.messageTimeMillis) <= 10 * DAY_MILLIS
    }

    fun pickBetterTitle(existingTitle: String, incomingTitle: String): String {
        val cleanExisting = existingTitle.trim()
        val cleanIncoming = incomingTitle.trim()
        if (cleanExisting.isBlank()) return cleanIncoming
        if (cleanIncoming.isBlank()) return cleanExisting

        val genericTitles = setOf("Active Subscription", "Cash on Delivery Order", "Upcoming Payment")
        if (cleanExisting in genericTitles && cleanIncoming !in genericTitles) return cleanIncoming
        if (cleanIncoming in genericTitles && cleanExisting !in genericTitles) return cleanExisting

        return if (cleanIncoming.length > cleanExisting.length &&
            cleanIncoming.contains(cleanExisting, ignoreCase = true)
        ) {
            cleanIncoming
        } else {
            cleanExisting
        }
    }

    fun isSameCalendarDay(millisA: Long, millisB: Long): Boolean {
        val calA = Calendar.getInstance().apply { timeInMillis = millisA }
        val calB = Calendar.getInstance().apply { timeInMillis = millisB }
        return calA.get(Calendar.YEAR) == calB.get(Calendar.YEAR) &&
            calA.get(Calendar.DAY_OF_YEAR) == calB.get(Calendar.DAY_OF_YEAR)
    }

    private fun isValidTransactionRef(raw: String): Boolean {
        if (raw.isBlank()) return false
        if (dateLikeTokenRegex.matches(raw)) return false
        val hasDigit = raw.any { it.isDigit() }
        if (!hasDigit) return false
        val alnumCount = raw.count { it.isLetterOrDigit() }
        // Avoid matching pure 4-digit years like "2026"
        if (raw.all { it.isDigit() } && raw.length == 4 && raw.toIntOrNull() in 1990..2099) {
            return false
        }
        return alnumCount >= 5
    }

    private fun normalizeRefToken(raw: String): String {
        return raw.uppercase(Locale.ROOT).replace(Regex("""[^A-Z0-9]"""), "")
    }

    private fun addTokensForPhrase(phrase: String, out: MutableSet<String>) {
        val strippedDlt = phrase
            .replace(Regex("""^[A-Za-z0-9]{2}-"""), "")
            .replace(Regex("""-[STPG]$""", RegexOption.IGNORE_CASE), "")
        val joined = strippedDlt.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]"""), "")
        addStemmedVariants(joined, out)

        strippedDlt.split(Regex("""[^A-Za-z0-9]+"""))
            .map { it.lowercase(Locale.ROOT) }
            .filter { it.length >= 3 }
            .forEach { word -> addStemmedVariants(word, out) }
    }

    private fun addStemmedVariants(token: String, out: MutableSet<String>) {
        if (token.length < 3 || token in genericSenderWords) return

        val canonical = senderStemAliases[token] ?: token
        if (canonical !in genericSenderWords) {
            out.add(canonical)
        }

        var stem = canonical
        for (suffix in trailingNoiseTokens) {
            if (stem.length > suffix.length + 2 && stem.endsWith(suffix)) {
                stem = stem.removeSuffix(suffix)
            }
        }
        val mappedStem = senderStemAliases[stem] ?: stem
        if (mappedStem.length >= 3 && mappedStem !in genericSenderWords) {
            out.add(mappedStem)
        }
    }

    private fun sendersOverlap(keysA: Set<String>, keysB: Set<String>): Boolean {
        if (keysA.isEmpty() || keysB.isEmpty()) return false
        if ((keysA intersect keysB).isNotEmpty()) return true
        return keysA.any { a ->
            a.length >= 4 && keysB.any { b ->
                b.length >= 4 && (a.startsWith(b) || b.startsWith(a))
            }
        }
    }
}
