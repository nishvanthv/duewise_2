package com.duewise.engine.fingerprints

import java.util.Locale

object ReferenceKeyExtractor {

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
}
