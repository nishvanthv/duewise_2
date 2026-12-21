package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.DueItemEntity
import com.example.data.local.DueItemRepository
import com.example.data.local.DueWiseDatabase
import com.example.data.local.LocalPreferencesRepository
import com.example.data.local.NotificationPrefsState
import com.example.data.local.SessionManager
import com.example.data.local.SyncState
import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.data.model.SourceType
import com.example.data.remote.AndroidNetworkMonitor
import com.example.data.remote.ApiResult
import com.example.data.remote.BackendClientFactory
import com.example.data.remote.GmailAccountDto
import com.example.data.remote.SyncJobDto
import com.example.data.sync.CloudSyncOutcome
import com.example.data.sync.CloudSyncRepository
import com.example.notifications.NotificationHelper
import com.example.scanner.GmailOAuthCallbackResult
import com.example.scanner.GmailOAuthCoordinator
import com.example.scanner.GoogleSignInCoordinator
import com.example.scanner.GoogleSignInOutcome
import com.example.scanner.NotificationScanner
import com.example.scanner.OnDeviceTransactionParser
import com.example.scanner.ScanCoordinator
import com.example.scanner.SmsScanner
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.TimeZone
import java.util.UUID

sealed class ActiveSheet {
    data object Sources : ActiveSheet()
    data object Account : ActiveSheet()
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
    val gmailError: String? = null
) {
    val activeSourceCount: Int
        get() = listOf(
            hasSmsPermission,
            hasNotificationAccess,
            linkedGmailAccounts.isNotEmpty()
        ).count { it }
}

data class CloudAccountState(
    val isSignedIn: Boolean = false,
    val userEmail: String? = null,
    val displayName: String? = null,
    val lastCloudSyncIso: String? = null,
    val isOnline: Boolean = true,
    val isAuthBusy: Boolean = false,
    val authError: String? = null,
    val pendingSyncCount: Int = 0,
    val gmailAccounts: List<GmailAccountDto> = emptyList(),
    val recentSyncJobs: List<SyncJobDto> = emptyList(),
    val notificationPrefs: NotificationPrefsState = NotificationPrefsState(),
    val hasPostNotificationsPermission: Boolean = true
)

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
    val cloud: CloudAccountState = CloudAccountState(),
    val lastScanMillis: Long? = null,
    val defaultCurrencySymbol: String = "₹",
    val scanBanner: ScanBannerMessage? = null,
    val activeSheet: ActiveSheet? = null,
    val pendingOAuthBrowserUrl: String? = null,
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
    private val sessionManager = SessionManager(application)
    private val networkMonitor = AndroidNetworkMonitor(application)

    private val internalState = MutableStateFlow(InternalUiState())

    private val backendApi = BackendClientFactory.create(
        sessionManager = sessionManager,
        onSessionExpired = {
            internalState.update {
                it.copy(
                    gmailAccounts = emptyList(),
                    recentSyncJobs = emptyList(),
                    scanBanner = ScanBannerMessage(
                        text = "Your DueWise Cloud session expired. Please sign in again.",
                        isWarning = true
                    )
                )
            }
        }
    )

    private val cloudSyncRepo = CloudSyncRepository(
        api = backendApi,
        sessionManager = sessionManager,
        dueItemRepository = repository,
        networkMonitor = networkMonitor
    )

    private val smsScanner = SmsScanner(application)
    private val googleSignInCoordinator = GoogleSignInCoordinator(application)
    private val notificationScanner = NotificationScanner(application, database.capturedNotificationDao())
    private val scanCoordinator = ScanCoordinator(
        smsScanner = smsScanner,
        notificationScanner = notificationScanner,
        repository = repository,
        cloudSyncRepository = cloudSyncRepo
    )

    private var connectGmailAfterAuth = false

    val uiState: StateFlow<DueWiseUiState> = combine(
        repository.allItems,
        prefsRepo.prefsFlow,
        sessionManager.sessionFlow,
        networkMonitor.isOnline,
        internalState
    ) { items, prefs, session, isOnline, internal ->
        val pendingCount = items.count {
            it.syncState == SyncState.PENDING_UPDATE || it.syncState == SyncState.PENDING_DELETE
        }
        val connectedEmails = internal.gmailAccounts.map { it.gmailEmail }
        DueWiseUiState(
            selectedTab = internal.selectedTab,
            allItems = items,
            showCompleted = internal.showCompleted,
            isScanning = internal.isScanning,
            sources = SourcePermissionsState(
                hasSmsPermission = internal.hasSmsPermission,
                hasNotificationAccess = internal.hasNotificationAccess,
                linkedGmailAccounts = connectedEmails,
                allInboxScanEnabled = prefs.allInboxScanEnabled,
                isGmailLinking = internal.isGmailLinking,
                gmailError = internal.gmailError
            ),
            cloud = CloudAccountState(
                isSignedIn = session != null,
                userEmail = session?.email,
                displayName = session?.displayName,
                lastCloudSyncIso = session?.lastCloudSyncIso,
                isOnline = isOnline,
                isAuthBusy = internal.isAuthBusy,
                authError = internal.authError,
                pendingSyncCount = pendingCount,
                gmailAccounts = internal.gmailAccounts,
                recentSyncJobs = internal.recentSyncJobs,
                notificationPrefs = prefs.notificationPrefs,
                hasPostNotificationsPermission = internal.hasPostNotificationsPermission
            ),
            lastScanMillis = prefs.lastScanMillis,
            defaultCurrencySymbol = session?.defaultCurrency ?: prefs.defaultCurrencySymbol,
            scanBanner = internal.scanBanner,
            activeSheet = internal.activeSheet,
            pendingOAuthBrowserUrl = internal.pendingOAuthBrowserUrl,
            recentlyRemovedItem = internal.recentlyRemovedItem
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DueWiseUiState()
    )

    init {
        NotificationHelper.ensureChannels(application)
        refreshSourcePermissions()
        migrateAndPruneLegacyItemsIfNeeded()
        registerFcmTokenBestEffort()
        observeConnectivityAndBootstrapCloud()
    }

    override fun onCleared() {
        super.onCleared()
        networkMonitor.stop()
    }

    private fun observeConnectivityAndBootstrapCloud() {
        viewModelScope.launch {
            var wasOnline = networkMonitor.isCurrentlyOnline()
            if (wasOnline && sessionManager.currentSession() != null) {
                syncCloudStateSilently()
            }
            networkMonitor.isOnline
                .collect { nowOnline ->
                    if (nowOnline && !wasOnline && sessionManager.currentSession() != null) {
                        syncCloudStateSilently()
                    }
                    wasOnline = nowOnline
                }
        }
    }

    private suspend fun syncCloudStateSilently() {
        val prefs = prefsRepo.prefsFlow.first().notificationPrefs
        cloudSyncRepo.registerDeviceTokenIfPossible(prefs)
        cloudSyncRepo.syncDueItemsIncremental()
        refreshCloudGmailStatus()
    }

    private fun registerFcmTokenBestEffort() {
        runCatching {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (!token.isNullOrBlank()) {
                    viewModelScope.launch {
                        sessionManager.saveFcmToken(token)
                        val prefs = prefsRepo.prefsFlow.first().notificationPrefs
                        cloudSyncRepo.registerDeviceTokenIfPossible(prefs, token)
                    }
                }
            }
        }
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
        val app = getApplication<Application>()
        internalState.update {
            it.copy(
                hasSmsPermission = smsScanner.hasPermission(),
                hasNotificationAccess = notificationScanner.isEnabled(),
                hasPostNotificationsPermission = NotificationHelper.hasNotificationPermission(app)
            )
        }
        viewModelScope.launch {
            if (sessionManager.currentSession() != null && networkMonitor.isCurrentlyOnline()) {
                refreshCloudGmailStatus()
            }
        }
    }

    private suspend fun refreshCloudGmailStatus() {
        when (val res = cloudSyncRepo.fetchGmailStatus()) {
            is ApiResult.Success -> {
                internalState.update {
                    it.copy(
                        gmailAccounts = res.data.accounts,
                        recentSyncJobs = res.data.recentJobs
                    )
                }
            }
            is ApiResult.Failure -> Unit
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

    fun openAccountSheet() {
        internalState.update { it.copy(activeSheet = ActiveSheet.Account, authError = null) }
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
        connectGmailAfterAuth = false
        internalState.update {
            it.copy(
                activeSheet = null,
                gmailError = null,
                authError = null
            )
        }
    }

    fun dismissBanner() {
        internalState.update { it.copy(scanBanner = null) }
    }

    fun clearGmailError() {
        internalState.update { it.copy(gmailError = null) }
    }

    fun clearAuthError() {
        internalState.update { it.copy(authError = null) }
    }

    fun consumePendingOAuthBrowserUrl() {
        internalState.update { it.copy(pendingOAuthBrowserUrl = null) }
    }

    fun onGoogleSignInStarting() {
        internalState.update { it.copy(isAuthBusy = true, authError = null) }
    }

    fun onGoogleSignInOutcome(
        outcome: GoogleSignInOutcome,
        currency: String = uiState.value.defaultCurrencySymbol
    ) {
        when (outcome) {
            is GoogleSignInOutcome.Cancelled -> {
                internalState.update { it.copy(isAuthBusy = false) }
            }
            is GoogleSignInOutcome.NotConfigured -> {
                internalState.update { it.copy(isAuthBusy = false, authError = outcome.message) }
            }
            is GoogleSignInOutcome.Failed -> {
                internalState.update { it.copy(isAuthBusy = false, authError = outcome.message) }
            }
            is GoogleSignInOutcome.Success -> {
                viewModelScope.launch {
                    internalState.update { it.copy(isAuthBusy = true, authError = null) }
                    val tz = TimeZone.getDefault().id.ifBlank { "UTC" }
                    val cleanCurrency = currency.trim().take(8).ifBlank { "₹" }
                    when (
                        val res = cloudSyncRepo.signInWithGoogle(
                            idToken = outcome.idToken,
                            nonce = outcome.nonce,
                            timezone = tz,
                            defaultCurrency = cleanCurrency
                        )
                    ) {
                        is ApiResult.Success -> {
                            prefsRepo.setDefaultCurrencySymbol(res.data.defaultCurrency)
                            val shouldConnectGmail = connectGmailAfterAuth
                            connectGmailAfterAuth = false
                            internalState.update {
                                it.copy(
                                    isAuthBusy = false,
                                    authError = null,
                                    activeSheet = null,
                                    scanBanner = ScanBannerMessage(
                                        "Signed in with Google as ${res.data.email}. Syncing cloud records…"
                                    )
                                )
                            }
                            syncCloudStateSilently()
                            if (shouldConnectGmail) {
                                onLinkGmailClick()
                            }
                        }
                        is ApiResult.Failure -> {
                            internalState.update {
                                it.copy(isAuthBusy = false, authError = res.error.message)
                            }
                        }
                    }
                }
            }
        }
    }

    fun onLoginClick(email: String, password: String) {
        if (internalState.value.isAuthBusy) return
        viewModelScope.launch {
            internalState.update { it.copy(isAuthBusy = true, authError = null) }
            when (val res = cloudSyncRepo.login(email, password)) {
                is ApiResult.Success -> {
                    prefsRepo.setDefaultCurrencySymbol(res.data.defaultCurrency)
                    val shouldConnectGmail = connectGmailAfterAuth
                    connectGmailAfterAuth = false
                    internalState.update {
                        it.copy(
                            isAuthBusy = false,
                            authError = null,
                            activeSheet = null,
                            scanBanner = ScanBannerMessage("Signed in as ${res.data.email}. Syncing cloud records…")
                        )
                    }
                    syncCloudStateSilently()
                    if (shouldConnectGmail) {
                        onLinkGmailClick()
                    }
                }
                is ApiResult.Failure -> {
                    internalState.update {
                        it.copy(isAuthBusy = false, authError = res.error.message)
                    }
                }
            }
        }
    }

    fun onRegisterClick(
        email: String,
        password: String,
        displayName: String?,
        currency: String
    ) {
        if (internalState.value.isAuthBusy) return
        viewModelScope.launch {
            internalState.update { it.copy(isAuthBusy = true, authError = null) }
            val tz = TimeZone.getDefault().id.ifBlank { "UTC" }
            when (
                val res = cloudSyncRepo.register(
                    email = email,
                    password = password,
                    displayName = displayName,
                    timezone = tz,
                    defaultCurrency = currency
                )
            ) {
                is ApiResult.Success -> {
                    prefsRepo.setDefaultCurrencySymbol(res.data.defaultCurrency)
                    val shouldConnectGmail = connectGmailAfterAuth
                    connectGmailAfterAuth = false
                    internalState.update {
                        it.copy(
                            isAuthBusy = false,
                            authError = null,
                            activeSheet = null,
                            scanBanner = ScanBannerMessage("Account created for ${res.data.email}.")
                        )
                    }
                    val prefs = prefsRepo.prefsFlow.first().notificationPrefs
                    cloudSyncRepo.registerDeviceTokenIfPossible(prefs)
                    if (shouldConnectGmail) {
                        onLinkGmailClick()
                    }
                }
                is ApiResult.Failure -> {
                    internalState.update {
                        it.copy(isAuthBusy = false, authError = res.error.message)
                    }
                }
            }
        }
    }

    fun onLogoutClick() {
        if (internalState.value.isAuthBusy) return
        viewModelScope.launch {
            internalState.update { it.copy(isAuthBusy = true, authError = null) }
            cloudSyncRepo.logout(clearCloudCachedItems = true)
            googleSignInCoordinator.clearCredentialState()
            internalState.update {
                it.copy(
                    isAuthBusy = false,
                    activeSheet = null,
                    gmailAccounts = emptyList(),
                    recentSyncJobs = emptyList(),
                    scanBanner = ScanBannerMessage("Signed out. Local SMS and manual items remain on this device.")
                )
            }
        }
    }

    fun onDeleteAccountClick() {
        if (internalState.value.isAuthBusy) return
        viewModelScope.launch {
            internalState.update { it.copy(isAuthBusy = true, authError = null) }
            when (val res = cloudSyncRepo.deleteAccount()) {
                is ApiResult.Success -> {
                    googleSignInCoordinator.clearCredentialState()
                    internalState.update {
                        it.copy(
                            isAuthBusy = false,
                            activeSheet = null,
                            gmailAccounts = emptyList(),
                            recentSyncJobs = emptyList(),
                            scanBanner = ScanBannerMessage(
                                "Account and cloud data deleted (${res.data} Gmail connection(s) revoked)."
                            )
                        )
                    }
                }
                is ApiResult.Failure -> {
                    internalState.update {
                        it.copy(isAuthBusy = false, authError = res.error.message)
                    }
                }
            }
        }
    }

    fun onSyncCloudNowClick() {
        viewModelScope.launch {
            internalState.update { it.copy(isAuthBusy = true, authError = null) }
            when (val outcome = cloudSyncRepo.syncDueItemsIncremental()) {
                is CloudSyncOutcome.Synced -> {
                    refreshCloudGmailStatus()
                    internalState.update {
                        it.copy(
                            isAuthBusy = false,
                            activeSheet = null,
                            scanBanner = ScanBannerMessage(
                                "Cloud sync complete · ${outcome.reconcileSummary.upsertedCount} item(s) updated"
                            )
                        )
                    }
                }
                is CloudSyncOutcome.OfflineCached -> {
                    internalState.update {
                        it.copy(
                            isAuthBusy = false,
                            authError = "You are offline. Cached data is shown."
                        )
                    }
                }
                is CloudSyncOutcome.Failed -> {
                    internalState.update {
                        it.copy(isAuthBusy = false, authError = outcome.error.message)
                    }
                }
                is CloudSyncOutcome.NotSignedIn -> {
                    internalState.update {
                        it.copy(isAuthBusy = false, activeSheet = ActiveSheet.Account)
                    }
                }
            }
        }
    }

    fun onLinkGmailClick() {
        viewModelScope.launch {
            val session = sessionManager.currentSession()
            if (session == null) {
                connectGmailAfterAuth = true
                internalState.update {
                    it.copy(
                        activeSheet = ActiveSheet.Account,
                        authError = "Sign in or create a DueWise Cloud account to connect Gmail."
                    )
                }
                return@launch
            }
            internalState.update { it.copy(isGmailLinking = true, gmailError = null) }
            when (val res = cloudSyncRepo.startGmailConnect(GmailOAuthCoordinator.REDIRECT_URI)) {
                is ApiResult.Success -> {
                    internalState.update {
                        it.copy(
                            isGmailLinking = false,
                            pendingOAuthBrowserUrl = res.data
                        )
                    }
                }
                is ApiResult.Failure -> {
                    internalState.update {
                        it.copy(
                            isGmailLinking = false,
                            gmailError = res.error.message,
                            scanBanner = ScanBannerMessage(res.error.message, isWarning = true)
                        )
                    }
                }
            }
        }
    }

    fun onGmailOAuthCallback(result: GmailOAuthCallbackResult) {
        when (result) {
            is GmailOAuthCallbackResult.Connected -> {
                val label = result.email ?: "Gmail inbox"
                viewModelScope.launch {
                    internalState.update {
                        it.copy(
                            isGmailLinking = false,
                            gmailError = null,
                            scanBanner = ScanBannerMessage("Connected $label. Syncing bills in background…")
                        )
                    }
                    refreshCloudGmailStatus()
                    cloudSyncRepo.syncDueItemsIncremental()
                }
            }
            is GmailOAuthCallbackResult.Failed -> {
                internalState.update {
                    it.copy(
                        isGmailLinking = false,
                        gmailError = result.reason,
                        scanBanner = ScanBannerMessage(result.reason, isWarning = true)
                    )
                }
            }
        }
    }

    fun onNotificationOpened(eventType: String) {
        viewModelScope.launch {
            if (eventType == "GMAIL_AUTH_ERROR") {
                refreshCloudGmailStatus()
                internalState.update {
                    it.copy(
                        activeSheet = ActiveSheet.Sources,
                        gmailError = "A connected Gmail account requires re-authorization.",
                        scanBanner = ScanBannerMessage(
                            "Reconnect your Gmail account to resume automatic bill sync.",
                            isWarning = true
                        )
                    )
                }
            } else {
                syncCloudStateSilently()
            }
        }
    }

    fun onToggleAccountAllInbox(accountId: String, enabled: Boolean) {
        viewModelScope.launch {
            when (val res = cloudSyncRepo.updateAllInboxEnabled(accountId, enabled)) {
                is ApiResult.Success -> {
                    internalState.update { state ->
                        state.copy(
                            gmailAccounts = state.gmailAccounts.map {
                                if (it.id == accountId) res.data else it
                            }
                        )
                    }
                }
                is ApiResult.Failure -> {
                    internalState.update {
                        it.copy(gmailError = res.error.message)
                    }
                }
            }
        }
    }

    fun onDisconnectGmailAccount(accountId: String, email: String, purgeItems: Boolean) {
        viewModelScope.launch {
            when (val res = cloudSyncRepo.disconnectGmailAccount(accountId, purgeItems)) {
                is ApiResult.Success -> {
                    refreshCloudGmailStatus()
                    internalState.update {
                        it.copy(
                            gmailError = null,
                            scanBanner = ScanBannerMessage(
                                if (purgeItems) {
                                    "Disconnected $email and removed synced bills."
                                } else {
                                    "Disconnected $email. Existing bills remain saved locally."
                                }
                            )
                        )
                    }
                }
                is ApiResult.Failure -> {
                    internalState.update {
                        it.copy(
                            gmailError = res.error.message,
                            scanBanner = ScanBannerMessage(res.error.message, isWarning = true)
                        )
                    }
                }
            }
        }
    }

    fun onUpdateNotificationPreferences(updated: NotificationPrefsState) {
        viewModelScope.launch {
            prefsRepo.setNotificationPreferences(updated)
            cloudSyncRepo.syncNotificationPreferences(updated)
        }
    }

    fun onScanNowClick() {
        if (internalState.value.isScanning) return
        refreshSourcePermissions()
        val current = uiState.value

        if (current.sources.activeSourceCount == 0 && !current.cloud.isSignedIn) {
            internalState.update {
                it.copy(
                    activeSheet = ActiveSheet.Sources,
                    scanBanner = ScanBannerMessage(
                        text = "Sign in to connect Gmail or enable SMS / Notifications first.",
                        isWarning = true
                    )
                )
            }
            return
        }

        viewModelScope.launch {
            internalState.update { it.copy(isScanning = true, scanBanner = null, gmailError = null) }
            val report = scanCoordinator.scanAllAuthorized(
                syncCloudGmail = current.cloud.isSignedIn,
                connectedGmailCount = current.cloud.gmailAccounts.size,
                defaultCurrency = current.defaultCurrencySymbol
            )

            report.cloudStatus?.let { status ->
                internalState.update {
                    it.copy(
                        gmailAccounts = status.accounts,
                        recentSyncJobs = status.recentJobs
                    )
                }
            }

            val sourceText = if (report.sourcesScanned.isEmpty()) "device" else report.sourcesScanned.joinToString(" & ")
            val summary = when {
                report.cloudOffline ->
                    "Offline — showing cached data (scanned local sources)"
                report.newItemsAdded > 0 ->
                    "Checked ${report.messagesScanned} items via $sourceText · ${report.newItemsAdded} update(s)"
                report.messagesScanned > 0 ->
                    "Checked ${report.messagesScanned} items via $sourceText · Everything up to date"
                else ->
                    "No new upcoming payments or COD deliveries found"
            }
            val finalText = if (report.gmailErrors.isNotEmpty()) {
                "$summary (${report.gmailErrors.first()})"
            } else {
                summary
            }
            prefsRepo.recordScanCompleted(System.currentTimeMillis(), finalText)

            val latestUi = uiState.value
            val currentTabEmpty = latestUi.activeCountForTab(latestUi.selectedTab) == 0
            val nextTab = if (report.newItemsAdded > 0 && currentTabEmpty &&
                latestUi.selectedTab !in report.detectedCategories &&
                report.detectedCategories.isNotEmpty()
            ) {
                report.detectedCategories.first()
            } else {
                latestUi.selectedTab
            }

            internalState.update {
                it.copy(
                    selectedTab = nextTab,
                    isScanning = false,
                    scanBanner = ScanBannerMessage(
                        text = finalText,
                        isWarning = report.gmailErrors.isNotEmpty() || report.cloudOffline
                    )
                )
            }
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
            val saved = repository.saveManualOrEditedItem(entity)
            cloudSyncRepo.pushEntityEditIfConnected(saved)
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
            val updated = repository.toggleCompletedWithSync(item, nextCompleted)
            cloudSyncRepo.pushEntityEditIfConnected(updated)
            internalState.update {
                it.copy(
                    activeSheet = null,
                    recentlyRemovedItem = if (nextCompleted) updated else null
                )
            }
        }
    }

    fun onDeleteItem(item: DueItemEntity) {
        viewModelScope.launch {
            val tombstoned = repository.deleteWithSync(item)
            cloudSyncRepo.pushEntityDeleteIfConnected(tombstoned)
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
            val restored = repository.restoreUndoneItem(
                if (item.isPaidOrCompleted) item.copy(isPaidOrCompleted = false) else item
            )
            cloudSyncRepo.pushEntityEditIfConnected(restored)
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
        val hasPostNotificationsPermission: Boolean = true,
        val isGmailLinking: Boolean = false,
        val gmailError: String? = null,
        val isAuthBusy: Boolean = false,
        val authError: String? = null,
        val gmailAccounts: List<GmailAccountDto> = emptyList(),
        val recentSyncJobs: List<SyncJobDto> = emptyList(),
        val scanBanner: ScanBannerMessage? = null,
        val activeSheet: ActiveSheet? = null,
        val pendingOAuthBrowserUrl: String? = null,
        val recentlyRemovedItem: DueItemEntity? = null
    )
}
