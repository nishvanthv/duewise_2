package com.duewise.engine.dates

import com.duewise.engine.models.DueCategory
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

object DueDateExtractor {

    const val DAY_MILLIS = 24L * 60 * 60 * 1000L

    private val ordinalSuffixRegex = Regex("""\b(\d{1,2})(?:st|nd|rd|th)\b""", RegexOption.IGNORE_CASE)
    private val inNDaysRegex = Regex("""\bin\s+(\d{1,2})\s+days?\b""")
    private val collapseSpaceRegex = Regex("""\s+""")

    private val dateRegexes = listOf(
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

    fun extractDueDateMillis(
        text: String,
        referenceTimeMillis: Long,
        category: DueCategory,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        val normalizedText = text.replace(ordinalSuffixRegex, "$1")
        val lower = normalizedText.lowercase(Locale.ROOT)
        val cal = Calendar.getInstance(timeZone).apply {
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
        inNDaysRegex.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { days ->
            cal.add(Calendar.DAY_OF_YEAR, days)
            return cal.timeInMillis
        }

        val currentYear = cal.get(Calendar.YEAR)
        for ((regex, formats) in dateRegexes) {
            val rawMatch = regex.find(normalizedText)?.groupValues?.getOrNull(1) ?: continue
            val match = rawMatch
                .replace("Sept", "Sep", ignoreCase = true)
                .replace('-', ' ')
                .replace(collapseSpaceRegex, " ")
                .trim()
            for (fmt in formats) {
                val cleanFmt = fmt.replace('-', ' ')
                val parsed = runCatching {
                    SimpleDateFormat(cleanFmt, Locale.ENGLISH).apply {
                        isLenient = false
                        this.timeZone = timeZone
                    }.parse(match)
                }.getOrNull() ?: continue

                val parsedCal = Calendar.getInstance(timeZone).apply {
                    time = parsed
                    if (!cleanFmt.contains("y")) {
                        set(Calendar.YEAR, currentYear)
                        if (timeInMillis < referenceTimeMillis - 30L * DAY_MILLIS) {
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

    fun isSameCalendarDay(
        millisA: Long,
        millisB: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        val calA = Calendar.getInstance(timeZone).apply { timeInMillis = millisA }
        val calB = Calendar.getInstance(timeZone).apply { timeInMillis = millisB }
        return calA.get(Calendar.YEAR) == calB.get(Calendar.YEAR) &&
            calA.get(Calendar.DAY_OF_YEAR) == calB.get(Calendar.DAY_OF_YEAR)
    }
}
