package com.example.scanner

import com.example.data.local.DueItemRepository
import com.example.data.model.DueCategory
import com.example.data.model.ParsedTransactionCandidate
import com.example.data.model.SourceType
import com.example.data.remote.GmailSyncStatusResponseDto
import com.example.data.sync.CloudSyncOutcome
import com.example.data.sync.CloudSyncRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class ScanReport(
    val messagesScanned: Int,
    val newItemsAdded: Int,
    val sourcesScanned: List<String>,
    val gmailErrors: List<String> = emptyList(),
    val detectedCategories: List<DueCategory> = emptyList(),
    val cloudStatus: GmailSyncStatusResponseDto? = null,
    val cloudOffline: Boolean = false
)

data class SharedScanResult(
    val insertedCount: Int,
    val matchedCandidates: List<ParsedTransactionCandidate>
) {
    val primaryCategory: DueCategory?
        get() = matchedCandidates.firstOrNull()?.category
}

interface LocalSmsSource {
    fun hasPermission(): Boolean
    suspend fun scanInbox(defaultCurrency: String): SmsScanOutput
}

interface LocalNotificationSource {
    fun isEnabled(): Boolean
    suspend fun scanNotifications(defaultCurrency: String): NotificationScanOutput
}

class SmsScannerAdapter(private val smsScanner: SmsScanner) : LocalSmsSource {
    override fun hasPermission(): Boolean = smsScanner.hasPermission()
    override suspend fun scanInbox(defaultCurrency: String): SmsScanOutput =
        smsScanner.scanInbox(defaultCurrency)
}

class NotificationScannerAdapter(private val notificationScanner: NotificationScanner) : LocalNotificationSource {
    override fun isEnabled(): Boolean = notificationScanner.isEnabled()
    override suspend fun scanNotifications(defaultCurrency: String): NotificationScanOutput =
        notificationScanner.scanNotifications(defaultCurrency)
}

class ScanCoordinator(
    private val smsSource: LocalSmsSource,
    private val notificationSource: LocalNotificationSource,
    private val repository: DueItemRepository,
    private val cloudSyncRepository: CloudSyncRepository? = null
) {
    constructor(
        smsScanner: SmsScanner,
        notificationScanner: NotificationScanner,
        repository: DueItemRepository,
        cloudSyncRepository: CloudSyncRepository? = null
    ) : this(
        smsSource = SmsScannerAdapter(smsScanner),
        notificationSource = NotificationScannerAdapter(notificationScanner),
        repository = repository,
        cloudSyncRepository = cloudSyncRepository
    )

    suspend fun scanAllAuthorized(
        syncCloudGmail: Boolean,
        connectedGmailCount: Int = 0,
        defaultCurrency: String
    ): ScanReport = coroutineScope {
        val sourcesUsed = mutableListOf<String>()
        var totalInspected = 0
        val allCandidates = mutableListOf<ParsedTransactionCandidate>()
        val gmailErrors = mutableListOf<String>()

        val smsDeferred = if (smsSource.hasPermission()) {
            sourcesUsed.add("SMS")
            async { smsSource.scanInbox(defaultCurrency) }
        } else null

        val notifDeferred = if (notificationSource.isEnabled()) {
            sourcesUsed.add("Notifications")
            async { notificationSource.scanNotifications(defaultCurrency) }
        } else null

        val cloudDeferred = if (syncCloudGmail && cloudSyncRepository != null) {
            sourcesUsed.add(
                if (connectedGmailCount > 0) "Gmail Cloud ($connectedGmailCount)" else "DueWise Cloud"
            )
            async { cloudSyncRepository.triggerGmailSyncAndPull() }
        } else null

        smsDeferred?.await()?.let { smsOut ->
            totalInspected += smsOut.messagesInspected
            allCandidates.addAll(smsOut.candidates)
        }

        notifDeferred?.await()?.let { notifOut ->
            totalInspected += notifOut.notificationsInspected
            allCandidates.addAll(notifOut.candidates)
        }

        val localInserted = repository.insertParsedCandidates(allCandidates)

        val cloudReport = cloudDeferred?.await()
        var cloudAdded = 0
        var cloudOffline = false
        if (cloudReport != null) {
            totalInspected += cloudReport.messagesScanned
            gmailErrors.addAll(cloudReport.accountErrors)
            when (val outcome = cloudReport.cloudOutcome) {
                is CloudSyncOutcome.Synced -> {
                    cloudAdded = outcome.reconcileSummary.upsertedCount
                }
                is CloudSyncOutcome.OfflineCached -> {
                    cloudOffline = true
                }
                is CloudSyncOutcome.Failed -> {
                    gmailErrors.add(outcome.error.message)
                }
                is CloudSyncOutcome.NotSignedIn -> Unit
            }
        }

        ScanReport(
            messagesScanned = totalInspected,
            newItemsAdded = localInserted + cloudAdded,
            sourcesScanned = sourcesUsed,
            gmailErrors = gmailErrors,
            detectedCategories = allCandidates.map { it.category }.distinct(),
            cloudStatus = cloudReport?.syncStatus,
            cloudOffline = cloudOffline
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
