package com.example.ui

import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

enum class DueUrgency {
    OVERDUE,
    URGENT,
    NORMAL,
    COMPLETED
}

object FormatUtils {
    fun formatCurrency(amount: Double, symbol: String): String {
        val isWhole = abs(amount - amount.toLong()) < 0.005
        val formatter = NumberFormat.getNumberInstance(
            if (symbol == "₹") Locale("en", "IN") else Locale.US
        ).apply {
            minimumFractionDigits = if (isWhole) 0 else 2
            maximumFractionDigits = 2
        }
        return "$symbol${formatter.format(amount)}"
    }

    fun formatDueLabel(dueDateMillis: Long?, isCompleted: Boolean): Pair<String, DueUrgency> {
        if (isCompleted) {
            return (dueDateMillis?.let { "Completed · ${shortDate(it)}" } ?: "Completed") to DueUrgency.COMPLETED
        }
        if (dueDateMillis == null) {
            return "Upcoming · No fixed date" to DueUrgency.NORMAL
        }

        val todayStart = startOfDay(System.currentTimeMillis())
        val dueStart = startOfDay(dueDateMillis)
        val diffDays = ((dueStart - todayStart) / (24L * 60 * 60 * 1000)).toInt()

        return when {
            diffDays < 0 -> "Overdue by ${-diffDays}d · ${shortDate(dueDateMillis)}" to DueUrgency.OVERDUE
            diffDays == 0 -> "Due today · ${shortDate(dueDateMillis)}" to DueUrgency.URGENT
            diffDays == 1 -> "Due tomorrow · ${shortDate(dueDateMillis)}" to DueUrgency.URGENT
            diffDays <= 3 -> "Due in ${diffDays}d · ${shortDate(dueDateMillis)}" to DueUrgency.URGENT
            else -> "Due ${shortDate(dueDateMillis)}" to DueUrgency.NORMAL
        }
    }

    fun shortDate(millis: Long): String {
        return SimpleDateFormat("d MMM", Locale.ENGLISH).format(Date(millis))
    }

    fun fullDate(millis: Long): String {
        return SimpleDateFormat("EEE, d MMM yyyy", Locale.ENGLISH).format(Date(millis))
    }

    fun startOfDay(millis: Long): Long {
        return Calendar.getInstance().apply {
            timeInMillis = millis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    fun noonDaysFromNow(days: Int): Long {
        return Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, days)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
}
