package com.example.scanner

import com.example.data.local.DueItemRepository
import com.example.data.model.DueCategory
import com.example.data.model.ParsedTransactionCandidate
import com.example.data.model.SourceType
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

data class ScanReport(
    val messagesScanned: Int,
    val newItemsAdded: Int,
    val sourcesScanned: List<String>,
    val gmailErrors: List<String> = emptyList(),
    val detectedCategories: List<DueCategory> = emptyList()
)

data class SharedScanResult(
    val insertedCount: Int,
    val matchedCandidates: List<ParsedTransactionCandidate>
) {
    val primaryCategory: DueCategory?
        get() = matchedCandidates.firstOrNull()?.category
}

class ScanCoordinator(
    private val smsScanner: SmsScanner,
    private val notificationScanner: NotificationScanner,
    private val gmailScanner: GmailScanner,
    private val repository: DueItemRepository
) {
    suspend fun scanAllAuthorized(
        gmailTokensByEmail: Map<String, String>,
        allInboxMode: Boolean,
        defaultCurrency: String
    ): ScanReport = coroutineScope {
        val sourcesUsed = mutableListOf<String>()
        var totalInspected = 0
        val allCandidates = mutableListOf<ParsedTransactionCandidate>()
        val gmailErrors = mutableListOf<String>()

        val smsDeferred = if (smsScanner.hasPermission()) {
            sourcesUsed.add("SMS")
            async { smsScanner.scanInbox(defaultCurrency) }
        } else null

        val notifDeferred = if (notificationScanner.isEnabled()) {
            sourcesUsed.add("Notifications")
            async { notificationScanner.scanNotifications(defaultCurrency) }
        } else null

        val gmailDeferreds = if (gmailTokensByEmail.isNotEmpty()) {
            sourcesUsed.add("Gmail (${gmailTokensByEmail.size})")
            gmailTokensByEmail.entries.map { (email, token) ->
                async {
                    email to runCatching {
                        gmailScanner.scanInbox(
                            accountEmail = email,
                            accessToken = token,
                            allInboxMode = allInboxMode,
                            defaultCurrency = defaultCurrency
                        )
                    }
                }
            }
        } else emptyList()

        smsDeferred?.await()?.let { smsOut ->
            totalInspected += smsOut.messagesInspected
            allCandidates.addAll(smsOut.candidates)
        }

        notifDeferred?.await()?.let { notifOut ->
            totalInspected += notifOut.notificationsInspected
            allCandidates.addAll(notifOut.candidates)
        }

        gmailDeferreds.awaitAll().forEach { (email, result) ->
            result.fold(
                onSuccess = { gmailOut ->
                    totalInspected += gmailOut.emailsInspected
                    allCandidates.addAll(gmailOut.candidates)
                },
                onFailure = { err ->
                    gmailErrors.add("$email: ${err.localizedMessage ?: "sync skipped"}")
                }
            )
        }

        val insertedCount = repository.insertParsedCandidates(allCandidates)

        ScanReport(
            messagesScanned = totalInspected,
            newItemsAdded = insertedCount,
            sourcesScanned = sourcesUsed,
            gmailErrors = gmailErrors,
            detectedCategories = allCandidates.map { it.category }.distinct()
        )
    }

    suspend fun scanPastedText(
        rawText: String,
        senderOrSource: String,
        defaultCurrency: String
    ): Int {
        val result = extractAndSaveText(
            rawText = rawText,
            senderOrSource = senderOrSource,
            sourceType = SourceType.MANUAL,
            defaultCurrency = defaultCurrency
        )
        return result.insertedCount
    }

    suspend fun scanSharedText(
        rawText: String,
        senderOrSource: String,
        defaultCurrency: String
    ): SharedScanResult {
        return extractAndSaveText(
            rawText = rawText,
            senderOrSource = senderOrSource,
            sourceType = SourceType.SHARE,
            defaultCurrency = defaultCurrency
        )
    }

    private suspend fun extractAndSaveText(
        rawText: String,
        senderOrSource: String,
        sourceType: SourceType,
        defaultCurrency: String
    ): SharedScanResult {
        val singleMatch = OnDeviceTransactionParser.parse(
            rawText = rawText,
            sender = senderOrSource,
            sourceType = sourceType,
            defaultCurrency = defaultCurrency
        )

        val candidates = if (singleMatch != null) {
            listOf(singleMatch)
        } else {
            val blocks = rawText.split(Regex("""\n{2,}"""))
                .map { it.trim() }
                .filter { it.isNotBlank() }
            if (blocks.size > 1) {
                blocks.mapNotNull { chunk ->
                    OnDeviceTransactionParser.parse(
                        rawText = chunk,
                        sender = senderOrSource,
                        sourceType = sourceType,
                        defaultCurrency = defaultCurrency
                    )
                }
            } else {
                emptyList()
            }
        }

        val inserted = repository.insertParsedCandidates(candidates)
        return SharedScanResult(
            insertedCount = inserted,
            matchedCandidates = candidates
        )
    }
}
