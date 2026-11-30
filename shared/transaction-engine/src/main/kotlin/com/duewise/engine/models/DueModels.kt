package com.duewise.engine.models

enum class DueCategory(val label: String) {
    SUBSCRIPTION("Subscriptions"),
    COD("COD"),
    BILL("Bills")
}

enum class BillingCycle(val label: String) {
    ONE_TIME("One-time"),
    WEEKLY("Weekly"),
    MONTHLY("Monthly"),
    YEARLY("Yearly")
}

enum class SourceType(val badge: String) {
    SMS("SMS"),
    GMAIL("GMAIL"),
    NOTIFICATION("NOTIF"),
    SHARE("SHARED"),
    MANUAL("MANUAL")
}

data class ParsedTransactionCandidate(
    val title: String,
    val amount: Double,
    val currencySymbol: String,
    val category: DueCategory,
    val dueDateMillis: Long?,
    val billingCycle: BillingCycle,
    val sourceType: SourceType,
    val sourceSender: String,
    val rawSnippet: String,
    val sourceFingerprint: String,
    val referenceKeys: Set<String> = emptySet(),
    val messageTimeMillis: Long = System.currentTimeMillis()
)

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

data class MimeBody(
    val data: String? = null
)

data class MimeHeader(
    val name: String,
    val value: String
)

data class MimePayload(
    val mimeType: String? = null,
    val headers: List<MimeHeader> = emptyList(),
    val body: MimeBody? = null,
    val parts: List<MimePayload> = emptyList()
)

data class ExtractedEmailBodies(
    val primaryBody: String,
    val secondaryBody: String
)

data class TransactionParseInput(
    val rawText: String,
    val sender: String,
    val sourceType: SourceType,
    val appDisplayName: String? = null,
    val referenceTimeMillis: Long = System.currentTimeMillis(),
    val defaultCurrency: String = "₹",
    val externalMessageId: String? = null
)

sealed class ValidationResult {
    data object Valid : ValidationResult()
    data class Invalid(val reason: String) : ValidationResult()
}
