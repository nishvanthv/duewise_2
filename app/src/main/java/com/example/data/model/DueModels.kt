package com.example.data.model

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
