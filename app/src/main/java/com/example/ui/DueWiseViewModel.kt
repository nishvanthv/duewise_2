package com.example.ui

import android.accounts.AccountManager
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.DueItemEntity
import com.example.data.local.DueItemRepository
import com.example.data.local.DueWiseDatabase
import com.example.data.local.LocalPreferencesRepository
import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.data.model.SourceType
import com.example.scanner.GmailAuthManager
import com.example.scanner.GmailAuthOutcome
import com.example.scanner.GmailScanner
import com.example.scanner.NotificationScanner
import com.example.scanner.OnDeviceTransactionParser
import com.example.scanner.ScanCoordinator
import com.example.scanner.SmsScanner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

sealed class ActiveSheet {
    data object Sources : ActiveSheet()
    data class AddEdit(val item: DueItemEntity? = null) : ActiveSheet()
    data class Detail(val item: DueItemEntity) : ActiveSheet()
    data class PasteText(
        val initialText: String = "",
        val initialSourceLabel: String = ""
    ) : ActiveSheet()
}

data class SourcePermissionsState(
    val hasSmsPermission: Boolean = false,
    val hasNotificationAccess: Boolean = false,
    val linkedGmailAccounts: List<String> = emptyList(),
    val allInboxScanEnabled: Boolean = true,
    val isGmailLinking: Boolean = false,
    val gmailError: String? = null,
    val gmailNeedsSetupGuide: Boolean = false
) {
    val activeSourceCount: Int
        get() = listOf(
            hasSmsPermission,
            hasNotificationAccess,
            linkedGmailAccounts.isNotEmpty()
        ).count { it }
}

data class ScanBannerMessage(
    val text: String,
    val isWarning: Boolean = false
)

data class DueWiseUiState(
    val selectedTab: DueCategory = DueCategory.SUBSCRIPTION,
    val allItems: List<DueItemEntity> = emptyList(),
    val showCompleted: Boolean = false,
    val isScanning: Boolean = false,
    val sources: SourcePermissionsState = SourcePermissionsState(),
    val lastScanMillis: Long? = null,
    val defaultCurrencySymbol: String = "₹",
    val scanBanner: ScanBannerMessage? = null,
    val activeSheet: ActiveSheet? = null,
    val pendingAccountPickerIntent: Intent? = null,
    val pendingGmailResolution: PendingIntent? = null,
    val pendingGmailRecoverableIntent: Intent? = null,
    val recentlyRemovedItem: DueItemEntity? = null
) {
    fun itemsForTab(category: DueCategory): List<DueItemEntity> {
        return allItems.filter { item ->
            item.category == category && (showCompleted || !item.isPaidOrCompleted)
        }
    }

    fun isPastDateItem(
        item: DueItemEntity,
        todayStartMillis: Long = FormatUtils.startOfDay(System.currentTimeMillis())
    ): Boolean {
        val dueMillis = item.dueDateMillis ?: return false
        return FormatUtils.startOfDay(dueMillis) < todayStartMillis
    }

    fun upcomingItemsForTab(
        category: DueCategory,
        todayStartMillis: Long = FormatUtils.startOfDay(System.currentTimeMillis())
    ): List<DueItemEntity> {
        return itemsForTab(category).filter { !isPastDateItem(it, todayStartMillis) }
    }

    fun pastDateItemsForTab(
        category: DueCategory,
        todayStartMillis: Long = FormatUtils.startOfDay(System.currentTimeMillis())
    ): List<DueItemEntity> {
        return itemsForTab(category)
            .filter { isPastDateItem(it, todayStartMillis) }
            .sortedWith(
                compareBy<DueItemEntity> { it.isPaidOrCompleted }
                    .thenByDescending { it.dueDateMillis ?: Long.MIN_VALUE }
                    .thenByDescending { it.createdAtMillis }
            )
    }

    fun activeCountForTab(category: DueCategory): Int {
        return allItems.count { it.category == category && !it.isPaidOrCompleted }
    }

    fun upcomingActiveCountForTab(
        category: DueCategory,
        todayStartMillis: Long = FormatUtils.startOfDay(System.currentTimeMillis())
    ): Int {
        return allItems.count {
            it.category == category && !it.isPaidOrCompleted && !isPastDateItem(it, todayStartMillis)
        }
    }

    fun pastDateActiveCountForTab(
        category: DueCategory,
        todayStartMillis: Long = FormatUtils.startOfDay(System.currentTimeMillis())
    ): Int {
        return allItems.count {
            it.category == category && !it.isPaidOrCompleted && isPastDateItem(it, todayStartMillis)
        }
    }

    fun completedCountForTab(category: DueCategory): Int {
        return allItems.count { it.category == category && it.isPaidOrCompleted }
    }

    fun totalDueForSelectedTab(
        todayStartMillis: Long = FormatUtils.startOfDay(System.currentTimeMillis())
    ): Double {
        return allItems
            .filter {
                it.category == selectedTab &&
                    !it.isPaidOrCompleted &&
                    !isPastDateItem(it, todayStartMillis)
            }
            .sumOf { it.amount }
    }

    fun primaryCurrencyForSelectedTab(
        todayStartMillis: Long = FormatUtils.startOfDay(System.currentTimeMillis())
    ): String {
        return allItems
            .firstOrNull {
                it.category == selectedTab &&
                    !it.isPaidOrCompleted &&
                    !isPastDateItem(it, todayStartMillis)
            }
            ?.currencySymbol
            ?: allItems
                .firstOrNull { it.category == selectedTab && !it.isPaidOrCompleted }
                ?.currencySymbol
            ?: defaultCurrencySymbol
    }

    fun nextDueItemForSelectedTab(
        todayStartMillis: Long = FormatUtils.startOfDay(System.currentTimeMillis())
    ): DueItemEntity? {
        return allItems
            .filter {
                it.category == selectedTab &&
                    !it.isPaidOrCompleted &&
                    it.dueDateMillis != null &&
                    !isPastDateItem(it, todayStartMillis)
            }
            .minByOrNull { it.dueDateMillis!! }
    }
}

class DueWiseViewModel(application: Application) : AndroidViewModel(application) {
    private val database = DueWiseDatabase.getInstance(application)
    private val repository = DueItemRepository(database.dueItemDao())
    private val prefsRepo = LocalPreferencesRepository(application)
    private val smsScanner = SmsScanner(application)
    private val notificationScanner = NotificationScanner(application, database.capturedNotificationDao())
    private val gmailScanner = GmailScanner()
    private val gmailAuthManager = GmailAuthManager(application)
    private val scanCoordinator = ScanCoordinator(
        smsScanner = smsScanner,
        notificationScanner = notificationScanner,
        gmailScanner = gmailScanner,
        repository = repository
    )

    private val cachedTokensByEmail = mutableMapOf<String, String>()
    private var pendingAuthEmail: String? = null
    private var scanPendingAfterGmailAuth = false

    private val internalState = MutableStateFlow(InternalUiState())

    val uiState: StateFlow<DueWiseUiState> = combine(
        repository.allItems,
        prefsRepo.prefsFlow,
        internalState
    ) { items, prefs, internal ->
        DueWiseUiState(
            selectedTab = internal.selectedTab,
            allItems = items,
            showCompleted = internal.showCompleted,
            isScanning = internal.isScanning,
            sources = SourcePermissionsState(
                hasSmsPermission = internal.hasSmsPermission,
                hasNotificationAccess = internal.hasNotificationAccess,
                linkedGmailAccounts = prefs.linkedGmailAccounts,
                allInboxScanEnabled = prefs.allInboxScanEnabled,
                isGmailLinking = internal.isGmailLinking,
                gmailError = internal.gmailError,
                gmailNeedsSetupGuide = internal.gmailNeedsSetupGuide
            ),
            lastScanMillis = prefs.lastScanMillis,
            defaultCurrencySymbol = prefs.defaultCurrencySymbol,
            scanBanner = internal.scanBanner,
            activeSheet = internal.activeSheet,
            pendingAccountPickerIntent = internal.pendingAccountPickerIntent,
            pendingGmailResolution = internal.pendingGmailResolution,
            pendingGmailRecoverableIntent = internal.pendingGmailRecoverableIntent,
            recentlyRemovedItem = internal.recentlyRemovedItem
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DueWiseUiState()
    )

    init {
        refreshSourcePermissions()
        migrateAndPruneLegacyItemsIfNeeded()
    }

    private fun migrateAndPruneLegacyItemsIfNeeded() {
        viewModelScope.launch {
            val prefs = prefsRepo.prefsFlow.first()
            if (prefs.parserVersion < OnDeviceTransactionParser.PARSER_VERSION) {
                val pruned = repository.pruneInvalidScannedItems(prefs.defaultCurrencySymbol)
                prefsRepo.setParserVersion(OnDeviceTransactionParser.PARSER_VERSION)
                if (pruned > 0) {
                    internalState.update {
                        it.copy(
                            scanBanner = ScanBannerMessage(
                                "Clubbed/cleaned $pruned duplicate or non-due entr${if (pruned == 1) "y" else "ies"}."
                            )
                        )
                    }
                }
            }
        }
    }

    fun refreshSourcePermissions() {
        internalState.update {
            it.copy(
                hasSmsPermission = smsScanner.hasPermission(),
                hasNotificationAccess = notificationScanner.isEnabled()
            )
        }
    }

    fun onTabSelected(category: DueCategory) {
        internalState.update { it.copy(selectedTab = category) }
    }

    fun onToggleShowCompleted() {
        internalState.update { it.copy(showCompleted = !it.showCompleted) }
    }

    fun openSourcesSheet() {
        refreshSourcePermissions()
        internalState.update { it.copy(activeSheet = ActiveSheet.Sources) }
    }

    fun openAddSheet() {
        internalState.update { it.copy(activeSheet = ActiveSheet.AddEdit(null)) }
    }

    fun openEditSheet(item: DueItemEntity) {
        internalState.update { it.copy(activeSheet = ActiveSheet.AddEdit(item)) }
    }

    fun openDetailSheet(item: DueItemEntity) {
        internalState.update { it.copy(activeSheet = ActiveSheet.Detail(item)) }
    }

    fun openPasteTextSheet(initialText: String = "", initialSourceLabel: String = "") {
        internalState.update {
            it.copy(
                activeSheet = ActiveSheet.PasteText(
                    initialText = initialText,
                    initialSourceLabel = initialSourceLabel
                )
            )
        }
    }

    fun dismissSheet() {
        internalState.update {
            it.copy(
                activeSheet = null,
                gmailError = null,
                gmailNeedsSetupGuide = false
            )
        }
    }

    fun dismissBanner() {
        internalState.update { it.copy(scanBanner = null) }
    }

    fun clearGmailError() {
        internalState.update { it.copy(gmailError = null, gmailNeedsSetupGuide = false) }
    }

    fun consumePendingAccountPickerIntent() {
        internalState.update { it.copy(pendingAccountPickerIntent = null) }
    }

    fun consumePendingGmailResolution() {
        internalState.update { it.copy(pendingGmailResolution = null) }
    }

    fun consumePendingGmailRecoverableIntent() {
        internalState.update { it.copy(pendingGmailRecoverableIntent = null) }
    }

    fun onLinkGmailClick(triggerScanAfter: Boolean = true) {
        scanPendingAfterGmailAuth = triggerScanAfter
        internalState.update {
            it.copy(
                gmailError = null,
                gmailNeedsSetupGuide = false,
                pendingAccountPickerIntent = gmailAuthManager.createAccountPickerIntent()
            )
        }
    }

    fun onAccountPickedFromManager(activity: Activity?, resultOk: Boolean, data: Intent?) {
        if (!resultOk) {
            scanPendingAfterGmailAuth = false
            internalState.update { it.copy(isGmailLinking = false) }
            return
        }
        val pickedEmail = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.trim()
        if (pickedEmail.isNullOrBlank()) {
            scanPendingAfterGmailAuth = false
            internalState.update {
                it.copy(
                    isGmailLinking = false,
                    gmailError = "No Google account was selected."
                )
            }
            return
        }

        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isGmailLinking = true,
                    gmailError = null,
                    gmailNeedsSetupGuide = false
                )
            }
            when (val outcome = gmailAuthManager.authorizeAccount(pickedEmail, activity)) {
                is GmailAuthOutcome.Authorized -> {
                    handleGmailTokenObtained(outcome.accessToken, outcome.accountEmail)
                }
                is GmailAuthOutcome.NeedsResolution -> {
                    pendingAuthEmail = outcome.accountEmail
                    internalState.update {
                        it.copy(
                            isGmailLinking = false,
                            pendingGmailResolution = outcome.pendingIntent
                        )
                    }
                }
                is GmailAuthOutcome.NeedsRecoverableIntent -> {
                    pendingAuthEmail = outcome.accountEmail
                    internalState.update {
                        it.copy(
                            isGmailLinking = false,
                            pendingGmailRecoverableIntent = outcome.intent
                        )
                    }
                }
                is GmailAuthOutcome.Failed -> {
                    scanPendingAfterGmailAuth = false
                    internalState.update {
                        it.copy(
                            isGmailLinking = false,
                            gmailError = outcome.message,
                            gmailNeedsSetupGuide = outcome.needsAndroidOAuthConfig,
                            scanBanner = ScanBannerMessage(outcome.message, isWarning = true)
                        )
                    }
                }
            }
        }
    }

    fun onGmailResolutionResult(activity: Activity?, resultOk: Boolean, data: Intent?) {
        val email = pendingAuthEmail
        if (!resultOk || email.isNullOrBlank()) {
            scanPendingAfterGmailAuth = false
            pendingAuthEmail = null
            val msg = "Gmail sign-in was cancelled before granting permission."
            internalState.update {
                it.copy(
                    isGmailLinking = false,
                    isScanning = false,
                    gmailError = msg,
                    gmailNeedsSetupGuide = true,
                    scanBanner = ScanBannerMessage(msg, isWarning = true)
                )
            }
            return
        }

        val token = gmailAuthManager.extractTokenFromIntent(activity, data)
        if (token.isNullOrBlank()) {
            viewModelScope.launch {
                when (val fallback = gmailAuthManager.fetchTokenViaGoogleAuthUtil(email)) {
                    is GmailAuthOutcome.Authorized -> {
                        pendingAuthEmail = null
                        handleGmailTokenObtained(fallback.accessToken, fallback.accountEmail)
                    }
                    is GmailAuthOutcome.NeedsRecoverableIntent -> {
                        internalState.update {
                            it.copy(
                                isGmailLinking = false,
                                pendingGmailRecoverableIntent = fallback.intent
                            )
                        }
                    }
                    is GmailAuthOutcome.NeedsResolution -> {
                        internalState.update {
                            it.copy(
                                isGmailLinking = false,
                                pendingGmailResolution = fallback.pendingIntent
                            )
                        }
                    }
                    is GmailAuthOutcome.Failed -> {
                        scanPendingAfterGmailAuth = false
                        pendingAuthEmail = null
                        internalState.update {
                            it.copy(
                                isGmailLinking = false,
                                isScanning = false,
                                gmailError = fallback.message,
                                gmailNeedsSetupGuide = fallback.needsAndroidOAuthConfig
                            )
                        }
                    }
                }
            }
            return
        }

        pendingAuthEmail = null
        viewModelScope.launch {
            handleGmailTokenObtained(token, email)
        }
    }

    fun onGmailRecoverableResult(resultOk: Boolean) {
        val email = pendingAuthEmail
        if (!resultOk || email.isNullOrBlank()) {
            scanPendingAfterGmailAuth = false
            pendingAuthEmail = null
            val msg = "Gmail access approval was cancelled."
            internalState.update {
                it.copy(
                    isGmailLinking = false,
                    isScanning = false,
                    gmailError = msg,
                    gmailNeedsSetupGuide = true,
                    scanBanner = ScanBannerMessage(msg, isWarning = true)
                )
            }
            return
        }

        viewModelScope.launch {
            internalState.update { it.copy(isGmailLinking = true, gmailError = null) }
            when (val outcome = gmailAuthManager.fetchTokenViaGoogleAuthUtil(email)) {
                is GmailAuthOutcome.Authorized -> {
                    pendingAuthEmail = null
                    handleGmailTokenObtained(outcome.accessToken, outcome.accountEmail)
                }
                is GmailAuthOutcome.NeedsRecoverableIntent -> {
                    internalState.update {
                        it.copy(
                            isGmailLinking = false,
                            pendingGmailRecoverableIntent = outcome.intent
                        )
                    }
                }
                is GmailAuthOutcome.NeedsResolution -> {
                    internalState.update {
                        it.copy(
                            isGmailLinking = false,
                            pendingGmailResolution = outcome.pendingIntent
                        )
                    }
                }
                is GmailAuthOutcome.Failed -> {
                    scanPendingAfterGmailAuth = false
                    pendingAuthEmail = null
                    internalState.update {
                        it.copy(
                            isGmailLinking = false,
                            isScanning = false,
                            gmailError = outcome.message,
                            gmailNeedsSetupGuide = outcome.needsAndroidOAuthConfig
                        )
                    }
                }
            }
        }
    }

    fun onUnlinkGmailAccount(email: String) {
        cachedTokensByEmail.remove(email)
        viewModelScope.launch {
            prefsRepo.removeLinkedGmailAccount(email)
            internalState.update {
                it.copy(
                    gmailError = null,
                    scanBanner = ScanBannerMessage("Unlinked $email. Existing detected bills remain saved locally.")
                )
            }
        }
    }

    fun onToggleAllInboxScanner(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setAllInboxScanEnabled(enabled)
        }
    }

    fun onScanNowClick(activity: Activity? = null) {
        if (internalState.value.isScanning) return
        refreshSourcePermissions()
        val current = uiState.value

        if (current.sources.activeSourceCount == 0) {
            internalState.update {
                it.copy(
                    activeSheet = ActiveSheet.Sources,
                    scanBanner = ScanBannerMessage(
                        text = "Link a Gmail account or enable SMS / Notifications first.",
                        isWarning = true
                    )
                )
            }
            return
        }

        viewModelScope.launch {
            internalState.update { it.copy(isScanning = true, scanBanner = null, gmailError = null) }

            val linkedAccounts = current.sources.linkedGmailAccounts
            val authErrors = mutableListOf<String>()
            for (email in linkedAccounts) {
                if (cachedTokensByEmail[email].isNullOrBlank()) {
                    when (val auth = gmailAuthManager.authorizeAccount(email, activity)) {
                        is GmailAuthOutcome.Authorized -> {
                            cachedTokensByEmail[email] = auth.accessToken
                        }
                        is GmailAuthOutcome.NeedsResolution -> {
                            pendingAuthEmail = email
                            scanPendingAfterGmailAuth = true
                            internalState.update {
                                it.copy(
                                    isScanning = false,
                                    pendingGmailResolution = auth.pendingIntent
                                )
                            }
                            return@launch
                        }
                        is GmailAuthOutcome.NeedsRecoverableIntent -> {
                            pendingAuthEmail = email
                            scanPendingAfterGmailAuth = true
                            internalState.update {
                                it.copy(
                                    isScanning = false,
                                    pendingGmailRecoverableIntent = auth.intent
                                )
                            }
                            return@launch
                        }
                        is GmailAuthOutcome.Failed -> {
                            authErrors.add("$email: ${auth.message}")
                        }
                    }
                }
            }

            runScanInternal(
                allInboxMode = current.sources.allInboxScanEnabled,
                defaultCurrency = current.defaultCurrencySymbol,
                preScanErrors = authErrors
            )
        }
    }

    fun onReceiveSharedText(rawText: String, subject: String?) {
        val trimmedText = rawText.trim()
        val trimmedSubject = subject?.trim().orEmpty()
        val combined = listOfNotNull(
            trimmedSubject.takeIf { it.isNotBlank() && !trimmedText.contains(it, ignoreCase = true) },
            trimmedText.takeIf { it.isNotBlank() }
        ).joinToString("\n")
        if (combined.isBlank()) return

        val sourceLabel = trimmedSubject.take(40).ifBlank { "Shared Email" }
        viewModelScope.launch {
            val defaultCurrency = uiState.value.defaultCurrencySymbol
            val result = scanCoordinator.scanSharedText(
                rawText = combined,
                senderOrSource = sourceLabel,
                defaultCurrency = defaultCurrency
            )
            val firstMatch = result.matchedCandidates.firstOrNull()
            when {
                result.insertedCount > 0 && firstMatch != null -> {
                    val amountText = FormatUtils.formatCurrency(firstMatch.amount, firstMatch.currencySymbol)
                    internalState.update {
                        it.copy(
                            selectedTab = firstMatch.category,
                            activeSheet = null,
                            scanBanner = ScanBannerMessage(
                                if (result.insertedCount == 1) {
                                    "Added \"${firstMatch.title}\" ($amountText) from shared email."
                                } else {
                                    "Added ${result.insertedCount} upcoming payments from shared email."
                                }
                            )
                        )
                    }
                }
                firstMatch != null -> {
                    internalState.update {
                        it.copy(
                            selectedTab = firstMatch.category,
                            activeSheet = null,
                            scanBanner = ScanBannerMessage("Already tracking \"${firstMatch.title}\".")
                        )
                    }
                }
                else -> {
                    internalState.update {
                        it.copy(
                            activeSheet = ActiveSheet.PasteText(
                                initialText = combined,
                                initialSourceLabel = sourceLabel
                            ),
                            scanBanner = ScanBannerMessage(
                                text = "Review or edit the shared email below to save an upcoming due.",
                                isWarning = true
                            )
                        )
                    }
                }
            }
        }
    }

    private suspend fun handleGmailTokenObtained(token: String, email: String) {
        cachedTokensByEmail[email] = token
        prefsRepo.addLinkedGmailAccount(email)
        val prefs = prefsRepo.prefsFlow.first()
        internalState.update {
            it.copy(
                isGmailLinking = false,
                gmailError = null,
                gmailNeedsSetupGuide = false,
                scanBanner = ScanBannerMessage("Linked $email (${prefs.linkedGmailAccounts.size} total). Scanning inbox...")
            )
        }
        if (scanPendingAfterGmailAuth) {
            scanPendingAfterGmailAuth = false
            internalState.update { it.copy(isScanning = true) }
            runScanInternal(
                allInboxMode = prefs.allInboxScanEnabled,
                defaultCurrency = prefs.defaultCurrencySymbol
            )
        }
    }

    private suspend fun runScanInternal(
        allInboxMode: Boolean,
        defaultCurrency: String,
        preScanErrors: List<String> = emptyList()
    ) {
        val linkedAccounts = prefsRepo.prefsFlow.first().linkedGmailAccounts
        val activeTokens = linkedAccounts.mapNotNull { email ->
            cachedTokensByEmail[email]?.let { token -> email to token }
        }.toMap()

        val report = scanCoordinator.scanAllAuthorized(
            gmailTokensByEmail = activeTokens,
            allInboxMode = allInboxMode,
            defaultCurrency = defaultCurrency
        )
        val allErrors = preScanErrors + report.gmailErrors
        val sourceText = if (report.sourcesScanned.isEmpty()) "device" else report.sourcesScanned.joinToString(" & ")
        val summary = when {
            report.newItemsAdded > 0 ->
                "Scanned ${report.messagesScanned} items via $sourceText · ${report.newItemsAdded} new due found"
            report.messagesScanned > 0 ->
                "Scanned ${report.messagesScanned} items via $sourceText · Everything up to date"
            else ->
                "No upcoming payments or COD deliveries found yet"
        }
        val finalText = if (allErrors.isNotEmpty()) {
            "$summary (${allErrors.first()})"
        } else {
            summary
        }
        prefsRepo.recordScanCompleted(System.currentTimeMillis(), finalText)

        val currentUi = uiState.value
        val currentTabEmpty = currentUi.activeCountForTab(currentUi.selectedTab) == 0
        val nextTab = if (report.newItemsAdded > 0 && currentTabEmpty &&
            currentUi.selectedTab !in report.detectedCategories &&
            report.detectedCategories.isNotEmpty()
        ) {
            report.detectedCategories.first()
        } else {
            currentUi.selectedTab
        }

        internalState.update {
            it.copy(
                selectedTab = nextTab,
                isScanning = false,
                scanBanner = ScanBannerMessage(
                    text = finalText,
                    isWarning = allErrors.isNotEmpty()
                )
            )
        }
    }

    fun onScanPastedText(rawText: String, sourceLabel: String) {
        viewModelScope.launch {
            val inserted = scanCoordinator.scanPastedText(
                rawText = rawText,
                senderOrSource = sourceLabel,
                defaultCurrency = uiState.value.defaultCurrencySymbol
            )
            internalState.update {
                it.copy(
                    activeSheet = null,
                    scanBanner = if (inserted > 0) {
                        ScanBannerMessage("Extracted $inserted upcoming payment locally.")
                    } else {
                        ScanBannerMessage(
                            "No confirmed upcoming payment, subscription renewal, or COD order detected in that text.",
                            isWarning = true
                        )
                    }
                )
            }
        }
    }

    fun onSaveManualItem(
        existingId: Long?,
        title: String,
        amount: Double,
        currencySymbol: String,
        category: DueCategory,
        dueDateMillis: Long?,
        billingCycle: BillingCycle,
        note: String,
        existingEntity: DueItemEntity?
    ) {
        viewModelScope.launch {
            val entity = if (existingEntity != null && existingId != null) {
                existingEntity.copy(
                    title = title.trim(),
                    amount = amount,
                    currencySymbol = currencySymbol,
                    category = category,
                    dueDateMillis = dueDateMillis,
                    billingCycle = billingCycle,
                    note = note.trim()
                )
            } else {
                DueItemEntity(
                    title = title.trim(),
                    amount = amount,
                    currencySymbol = currencySymbol,
                    category = category,
                    dueDateMillis = dueDateMillis,
                    billingCycle = billingCycle,
                    sourceType = SourceType.MANUAL,
                    sourceSender = "Manual entry",
                    note = note.trim(),
                    sourceFingerprint = "manual_${UUID.randomUUID()}"
                )
            }
            repository.saveManualOrEditedItem(entity)
            prefsRepo.setDefaultCurrencySymbol(currencySymbol)
            internalState.update {
                it.copy(
                    selectedTab = category,
                    activeSheet = null
                )
            }
        }
    }

    fun onToggleCompleted(item: DueItemEntity) {
        viewModelScope.launch {
            val nextCompleted = !item.isPaidOrCompleted
            repository.toggleCompleted(item.id, nextCompleted)
            internalState.update {
                it.copy(
                    activeSheet = null,
                    recentlyRemovedItem = if (nextCompleted) item else null
                )
            }
        }
    }

    fun onDeleteItem(item: DueItemEntity) {
        viewModelScope.launch {
            repository.deleteById(item.id)
            internalState.update {
                it.copy(
                    activeSheet = null,
                    recentlyRemovedItem = item
                )
            }
        }
    }

    fun onUndoLastAction() {
        val item = internalState.value.recentlyRemovedItem ?: return
        viewModelScope.launch {
            if (item.isPaidOrCompleted) {
                repository.saveManualOrEditedItem(item)
            } else {
                repository.saveManualOrEditedItem(item.copy(isPaidOrCompleted = false))
            }
            internalState.update { it.copy(recentlyRemovedItem = null) }
        }
    }

    fun clearUndoItem() {
        internalState.update { it.copy(recentlyRemovedItem = null) }
    }

    private data class InternalUiState(
        val selectedTab: DueCategory = DueCategory.SUBSCRIPTION,
        val showCompleted: Boolean = false,
        val isScanning: Boolean = false,
        val hasSmsPermission: Boolean = false,
        val hasNotificationAccess: Boolean = false,
        val isGmailLinking: Boolean = false,
        val gmailError: String? = null,
        val gmailNeedsSetupGuide: Boolean = false,
        val scanBanner: ScanBannerMessage? = null,
        val activeSheet: ActiveSheet? = null,
        val pendingAccountPickerIntent: Intent? = null,
        val pendingGmailResolution: PendingIntent? = null,
        val pendingGmailRecoverableIntent: Intent? = null,
        val recentlyRemovedItem: DueItemEntity? = null
    )
}
