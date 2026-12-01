package com.duewise.engine.imports

import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

data class ImportedStatementRow(
    val date: LocalDate,
    val description: String,
    val amount: BigDecimal,
    val currency: String = "INR",
    val reference: String? = null
)

data class CsvImportResult(
    val rows: List<ImportedStatementRow>,
    val errors: List<String>
)

object CsvFinancialStatementParser {
    private val dateFormats = listOf(
        DateTimeFormatter.ISO_LOCAL_DATE,
        DateTimeFormatter.ofPattern("dd/MM/yyyy"),
        DateTimeFormatter.ofPattern("dd-MM-yyyy"),
        DateTimeFormatter.ofPattern("MM/dd/yyyy")
    )

    fun parse(csv: String): CsvImportResult {
        val lines = csv.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return CsvImportResult(emptyList(), listOf("CSV is empty"))
        val header = parseLine(lines.first()).map { it.trim().lowercase() }
        val dateIndex = header.firstIndexOfFirst("date", "transaction date", "value date")
        val descriptionIndex = header.firstIndexOfFirst("description", "narration", "merchant", "details")
        val amountIndex = header.firstIndexOfFirst("amount", "debit", "withdrawal", "value")
        if (dateIndex < 0 || descriptionIndex < 0 || amountIndex < 0) {
            return CsvImportResult(emptyList(), listOf("CSV must contain date, description, and amount columns"))
        }
        val currencyIndex = header.firstIndexOfFirst("currency", "ccy")
        val referenceIndex = header.firstIndexOfFirst("reference", "reference id", "transaction id", "ref")
        val rows = mutableListOf<ImportedStatementRow>()
        val errors = mutableListOf<String>()
        lines.drop(1).forEachIndexed { offset, line ->
            val rowNumber = offset + 2
            val cells = parseLine(line)
            fun cell(index: Int) = cells.getOrNull(index)?.trim().orEmpty()
            val date = parseDate(cell(dateIndex))
            val amount = parseAmount(cell(amountIndex))
            val description = cell(descriptionIndex)
            if (date == null || amount == null || description.isBlank()) {
                errors += "Row $rowNumber is invalid: date, description, and numeric amount are required"
            } else {
                rows += ImportedStatementRow(
                    date = date,
                    description = description,
                    amount = amount,
                    currency = currencyIndex.takeIf { it >= 0 }?.let(::cell)?.ifBlank { "INR" } ?: "INR",
                    reference = referenceIndex.takeIf { it >= 0 }?.let(::cell)?.ifBlank { null }
                )
            }
        }
        return CsvImportResult(rows, errors)
    }

    private fun parseDate(value: String): LocalDate? = dateFormats.firstNotNullOfOrNull { format ->
        runCatching { LocalDate.parse(value, format) }.getOrNull()
    }

    private fun parseAmount(value: String): BigDecimal? {
        val normalized = value.replace(",", "").replace("₹", "").trim()
        if (normalized.isBlank()) return null
        return runCatching { BigDecimal(normalized) }.getOrNull()
    }

    private fun parseLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quoted = false
        var index = 0
        while (index < line.length) {
            when (val ch = line[index]) {
                '"' -> if (quoted && index + 1 < line.length && line[index + 1] == '"') {
                    current.append('"'); index++
                } else quoted = !quoted
                ',' -> if (quoted) current.append(ch) else { result += current.toString(); current.clear() }
                else -> current.append(ch)
            }
            index++
        }
        result += current.toString()
        return result
    }

    private fun List<String>.firstIndexOfFirst(vararg values: String): Int =
        indexOfFirst { it in values }
}
