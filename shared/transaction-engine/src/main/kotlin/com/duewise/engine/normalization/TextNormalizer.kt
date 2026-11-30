package com.duewise.engine.normalization

import java.util.Locale

object TextNormalizer {

    private val zeroWidthRegex = Regex("""[\u200B-\u200D\uFEFF\uFFFC]""")
    private val urlRegex = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val horizontalSpaceRegex = Regex("""[ \t\u00A0]+""")
    private val newlinePaddingRegex = Regex(""" *\n *""")
    private val excessNewlinesRegex = Regex("""\n{3,}""")
    private val anyWhitespaceRegex = Regex("""\s+""")
    private val dltPrefixRegex = Regex("""^[A-Za-z0-9]{2}-""")
    private val dltSuffixRegex = Regex("""-[STPG]$""", RegexOption.IGNORE_CASE)
    private val nonAlnumSpaceRegex = Regex("""[^A-Za-z0-9 ]""")

    private val genericMailDomains = setOf("gmail", "yahoo", "outlook", "hotmail", "mail", "noreply")

    fun prepareStructuredText(rawText: String): String {
        return rawText
            .replace(zeroWidthRegex, "")
            .replace(urlRegex, " ")
            .replace("\r\n", "\n")
            .replace(horizontalSpaceRegex, " ")
            .replace(newlinePaddingRegex, "\n")
            .replace(excessNewlinesRegex, "\n\n")
            .trim()
    }

    fun flattenText(structuredText: String): String {
        return structuredText.replace(anyWhitespaceRegex, " ").trim()
    }

    fun normalizeCurrency(raw: String): String {
        return when (raw.trim().uppercase(Locale.ROOT).removeSuffix(".")) {
            "₹", "RS", "INR", "RUPEES" -> "₹"
            "$", "USD" -> "$"
            "€", "EUR" -> "€"
            "£", "GBP" -> "£"
            else -> "₹"
        }
    }

    fun stripDltSenderAffixes(value: String): String {
        return value
            .replace(dltPrefixRegex, "")
            .replace(dltSuffixRegex, "")
    }

    fun cleanSenderName(sender: String): String {
        val trimmed = sender.trim()
        if (trimmed.isBlank()) return ""

        val displayPart = trimmed.substringBefore("<").substringBefore("·").trim().removeSurrounding("\"")
        if (displayPart.isNotBlank() && !displayPart.contains("@") && displayPart.length <= 32) {
            val strippedDlt = stripDltSenderAffixes(displayPart)
            if (strippedDlt.any { it.isLetter() }) return strippedDlt
        }

        if (trimmed.contains("@")) {
            val domain = trimmed.substringAfter("@").substringBefore(">").substringBefore(".")
            if (domain.isNotBlank() && domain !in genericMailDomains) {
                return domain.replaceFirstChar { it.uppercase() }
            }
        }

        val dltBody = stripDltSenderAffixes(trimmed)
            .replace(nonAlnumSpaceRegex, " ")
            .trim()
        return if (dltBody.any { it.isLetter() } && dltBody.length in 2..28) dltBody else ""
    }

    fun containsWord(text: String, word: String): Boolean {
        return Regex("""(?i)(?<![A-Za-z0-9])${Regex.escape(word)}(?![A-Za-z0-9])""").containsMatchIn(text)
    }

    fun extractFocusedSnippet(
        structuredText: String,
        matchStart: Int,
        matchEnd: Int
    ): String {
        val snippetStart = (matchStart - 130).coerceAtLeast(0)
        val snippetEnd = (matchEnd + 150).coerceAtMost(structuredText.length)
        val excerpt = flattenText(structuredText.substring(snippetStart, snippetEnd))
        return if (excerpt.length >= 24) excerpt.take(280) else flattenText(structuredText).take(280)
    }
}
