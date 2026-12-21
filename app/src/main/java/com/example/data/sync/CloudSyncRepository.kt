package com.example.data.sync

import com.example.data.local.CloudReconcileSummary
import com.example.data.local.DueItemEntity
import com.example.data.local.DueItemRepository
import com.example.data.local.NotificationPrefsState
import com.example.data.local.SessionManager
import com.example.data.local.SyncState
import com.example.data.local.UserSession
import com.example.data.remote.ApiResult
import com.example.data.remote.BackendApiException
import com.example.data.remote.DeviceNotificationPreferencesDto
import com.example.data.remote.DisconnectGmailAccountResponseDto
import com.example.data.remote.DueWiseBackendApi
import com.example.data.remote.GmailAccountDto
import com.example.data.remote.GmailSyncStatusResponseDto
import com.example.data.remote.GmailSyncTriggerRequestDto
import com.example.data.remote.GmailSyncTriggerResponseDto
import com.example.data.remote.GoogleSignInRequestDto
import com.example.data.remote.LoginRequestDto
import com.example.data.remote.LogoutRequestDto
import com.example.data.remote.NetworkMonitor
import com.example.data.remote.RegisterDeviceRequestDto
import com.example.data.remote.RegisterRequestDto
import com.example.data.remote.SyncJobDto
import com.example.data.remote.UpdateDevicePreferencesRequestDto
import com.example.data.remote.UpdateDueItemRequestDto
import com.example.data.remote.UpdateGmailAccountRequestDto
import com.example.data.remote.safeApiCall
import kotlinx.coroutines.delay

sealed class CloudSyncOutcome {
    data class Synced(
        val fetchedCount: Int,
        val reconcileSummary: CloudReconcileSummary,
        val flushedPendingCount: Int
    ) : CloudSyncOutcome()

    data object NotSignedIn : CloudSyncOutcome()
    data object OfflineCached : CloudSyncOutcome()
    data class Failed(val error: BackendApiException) : CloudSyncOutcome()
}

data class GmailSyncExecutionReport(
    val syncStatus: GmailSyncStatusResponseDto?,
    val messagesScanned: Int,
    val itemsUpserted: Int,
    val accountErrors: List<String>,
    val cloudOutcome: CloudSyncOutcome
)

class CloudSyncRepository(
    private val api: DueWiseBackendApi,
    private val sessionManager: SessionManager,
    private val dueItemRepository: DueItemRepository,
    private val networkMonitor: NetworkMonitor
) {

    suspend fun register(
        email: String,
        password: String,
        displayName: String?,
        timezone: String,
        defaultCurrency: String
    ): ApiResult<UserSession> {
        if (!networkMonitor.isCurrentlyOnline()) {
            return ApiResult.Failure(offlineException())
        }
        return when (
            val res = safeApiCall {
                api.register(
                    RegisterRequestDto(
                        email = email.trim(),
                        password = password,
                        displayName = displayName?.trim()?.takeIf { it.isNotEmpty() },
                        timezone = timezone,
                        defaultCurrency = defaultCurrency
                    )
                )
            }
        ) {
            is ApiResult.Success -> {
                val auth = res.data
                val session = UserSession(
                    userId = auth.user.id,
                    email = auth.user.email,
                    displayName = auth.user.displayName,
                    timezone = auth.user.timezone,
                    defaultCurrency = auth.user.defaultCurrency,
                    accessToken = auth.accessToken,
                    refreshToken = auth.refreshToken,
                    expiresAtEpochMs = System.currentTimeMillis() + (auth.expiresInSeconds * 1000L),
                    lastCloudSyncIso = null
                )
                sessionManager.saveSession(session)
                ApiResult.Success(session)
            }
            is ApiResult.Failure -> res
        }
    }

    suspend fun login(email: String, password: String): ApiResult<UserSession> {
        if (!networkMonitor.isCurrentlyOnline()) {
            return ApiResult.Failure(offlineException())
        }
        return when (
            val res = safeApiCall {
                api.login(LoginRequestDto(email = email.trim(), password = password))
            }
        ) {
            is ApiResult.Success -> ApiResult.Success(applyAuthenticatedSession(res.data))
            is ApiResult.Failure -> res
        }
    }

    suspend fun signInWithGoogle(
        idToken: String,
        nonce: String?,
        timezone: String,
        defaultCurrency: String
    ): ApiResult<UserSession> {
        if (!networkMonitor.isCurrentlyOnline()) {
            return ApiResult.Failure(offlineException())
        }
        return when (
            val res = safeApiCall {
                api.googleSignIn(
                    GoogleSignInRequestDto(
                        idToken = idToken,
                        nonce = nonce?.takeIf { it.isNotBlank() },
                        timezone = timezone,
                        defaultCurrency = defaultCurrency
                    )
                )
            }
        ) {
            is ApiResult.Success -> ApiResult.Success(applyAuthenticatedSession(res.data))
            is ApiResult.Failure -> res
        }
    }

    private suspend fun applyAuthenticatedSession(auth: com.example.data.remote.AuthResponseDto): UserSession {
        val existing = sessionManager.currentSession()
        val sameUser = existing?.userId == auth.user.id
        if (!sameUser) {
            dueItemRepository.deleteCloudBackedItems()
        }
        val session = UserSession(
            userId = auth.user.id,
            email = auth.user.email,
            displayName = auth.user.displayName,
            timezone = auth.user.timezone,
            defaultCurrency = auth.user.defaultCurrency,
            accessToken = auth.accessToken,
            refreshToken = auth.refreshToken,
            expiresAtEpochMs = System.currentTimeMillis() + (auth.expiresInSeconds * 1000L),
            lastCloudSyncIso = if (sameUser) existing?.lastCloudSyncIso else null
        )
        sessionManager.saveSession(session)
        return session
    }

    suspend fun logout(clearCloudCachedItems: Boolean = true) {
        val current = sessionManager.currentSession()
        val fcmToken = sessionManager.getFcmToken()
        if (current != null && networkMonitor.isCurrentlyOnline()) {
            safeApiCall {
                api.logout(
                    LogoutRequestDto(
                        refreshToken = current.refreshToken,
                        fcmToken = fcmToken
                    )
                )
            }
        }
        if (clearCloudCachedItems) {
            dueItemRepository.deleteCloudBackedItems()
        }
        sessionManager.clearSession(keepFcmToken = true)
    }

    suspend fun deleteAccount(): ApiResult<Int> {
        if (!networkMonitor.isCurrentlyOnline()) {
            return ApiResult.Failure(offlineException())
        }
        return when (val res = safeApiCall { api.deleteAccount() }) {
            is ApiResult.Success -> {
                dueItemRepository.deleteCloudBackedItems()
                sessionManager.clearSession(keepFcmToken = false)
                ApiResult.Success(res.data.revokedGmailAccounts)
            }
            is ApiResult.Failure -> res
        }
    }

    suspend fun startGmailConnect(
        redirectAfter: String = "duewise://oauth/callback"
    ): ApiResult<String> {
        if (!networkMonitor.isCurrentlyOnline()) {
            return ApiResult.Failure(offlineException())
        }
        return when (val res = safeApiCall { api.getGmailConnectUrl(redirectAfter) }) {
            is ApiResult.Success -> ApiResult.Success(res.data.authorizationUrl)
            is ApiResult.Failure -> res
        }
    }

    suspend fun fetchGmailStatus(): ApiResult<GmailSyncStatusResponseDto> {
        if (sessionManager.currentSession() == null) {
            return ApiResult.Failure(
                BackendApiException(401, "not_signed_in", "Sign in to DueWise Cloud first.")
            )
        }
        if (!networkMonitor.isCurrentlyOnline()) {
            return ApiResult.Failure(offlineException())
        }
        return safeApiCall { api.getGmailSyncStatus() }
    }

    suspend fun updateAllInboxEnabled(accountId: String, enabled: Boolean): ApiResult<GmailAccountDto> {
        if (!networkMonitor.isCurrentlyOnline()) {
            return ApiResult.Failure(offlineException())
        }
        return safeApiCall {
            api.updateGmailAccount(accountId, UpdateGmailAccountRequestDto(allInboxScanEnabled = enabled))
        }
    }

    suspend fun disconnectGmailAccount(
        accountId: String,
        purgeItems: Boolean
    ): ApiResult<DisconnectGmailAccountResponseDto> {
        if (!networkMonitor.isCurrentlyOnline()) {
            return ApiResult.Failure(offlineException())
        }
        return when (val res = safeApiCall { api.disconnectGmailAccount(accountId, purgeItems) }) {
            is ApiResult.Success -> {
                if (purgeItems) {
                    dueItemRepository.deleteItemsForGmailAccount(accountId)
                }
                ApiResult.Success(res.data)
            }
            is ApiResult.Failure -> res
        }
    }

    suspend fun syncDueItemsIncremental(forceFull: Boolean = false): CloudSyncOutcome {
        val session = sessionManager.currentSession() ?: return CloudSyncOutcome.NotSignedIn
        if (!networkMonitor.isCurrentlyOnline()) {
            return CloudSyncOutcome.OfflineCached
        }

        val flushedCount = flushPendingLocalMutations()

        val updatedAfter = if (forceFull) null else session.lastCloudSyncIso
        val includeDeleted = updatedAfter != null
        val pageSize = 200
        var offset = 0L
        var serverCheckpoint: String? = null
        val collected = mutableListOf<com.example.data.remote.DueItemDto>()

        while (true) {
            when (
                val pageRes = safeApiCall {
                    api.listDueItems(
                        updatedAfter = updatedAfter,
                        includeDeleted = if (includeDeleted) true else null,
                        limit = pageSize,
                        offset = offset
                    )
                }
            ) {
                is ApiResult.Success -> {
                    val body = pageRes.data
                    if (serverCheckpoint == null && body.serverTime.isNotBlank()) {
                        serverCheckpoint = body.serverTime
                    }
                    collected.addAll(body.items)
                    if (body.items.size < pageSize) {
                        break
                    }
                    offset += body.items.size
                }
                is ApiResult.Failure -> {
                    return CloudSyncOutcome.Failed(pageRes.error)
                }
            }
        }

        val summary = dueItemRepository.reconcileCloudItems(collected)
        if (!serverCheckpoint.isNullOrBlank()) {
            sessionManager.updateLastCloudSyncIso(serverCheckpoint)
        }

        return CloudSyncOutcome.Synced(
            fetchedCount = collected.size,
            reconcileSummary = summary,
            flushedPendingCount = flushedCount
        )
    }

    suspend fun triggerGmailSyncAndPull(
        accountId: String? = null,
        waitSync: Boolean = false,
        maxStatusPolls: Int = 12,
        pollDelayMs: Long = 1200L
    ): GmailSyncExecutionReport {
        if (sessionManager.currentSession() == null) {
            return GmailSyncExecutionReport(
                syncStatus = null,
                messagesScanned = 0,
                itemsUpserted = 0,
                accountErrors = emptyList(),
                cloudOutcome = CloudSyncOutcome.NotSignedIn
            )
        }
        if (!networkMonitor.isCurrentlyOnline()) {
            return GmailSyncExecutionReport(
                syncStatus = null,
                messagesScanned = 0,
                itemsUpserted = 0,
                accountErrors = emptyList(),
                cloudOutcome = CloudSyncOutcome.OfflineCached
            )
        }

        val triggerRes = safeApiCall {
            api.triggerGmailSync(
                wait = waitSync,
                request = GmailSyncTriggerRequestDto(accountId = accountId)
            )
        }

        val triggerBody: GmailSyncTriggerResponseDto = when (triggerRes) {
            is ApiResult.Success -> triggerRes.data
            is ApiResult.Failure -> {
                val fallbackSync = syncDueItemsIncremental()
                return GmailSyncExecutionReport(
                    syncStatus = null,
                    messagesScanned = 0,
                    itemsUpserted = 0,
                    accountErrors = listOf(triggerRes.error.message),
                    cloudOutcome = fallbackSync
                )
            }
        }

        val activeJobIds = buildSet {
            triggerBody.jobs
                .filter { it.status == "PENDING" || it.status == "RUNNING" }
                .forEach { add(it.id) }
            triggerBody.results
                .filter { it.status == "PENDING" || it.status == "RUNNING" }
                .forEach { add(it.jobId) }
        }

        var latestStatus: GmailSyncStatusResponseDto? = null
        if (activeJobIds.isNotEmpty()) {
<<<<<<< HEAD
            // `repeat` cannot be exited with a normal break; using a bounded loop
            // prevents unnecessary status requests after all jobs have completed.
=======
>>>>>>> origin/main
            for (poll in 0 until maxStatusPolls) {
                delay(pollDelayMs)
                val statusRes = safeApiCall { api.getGmailSyncStatus() }
                if (statusRes is ApiResult.Success) {
                    latestStatus = statusRes.data
                    val stillActive = statusRes.data.recentJobs.any { job ->
                        job.id in activeJobIds && (job.status == "PENDING" || job.status == "RUNNING")
                    }
                    if (!stillActive) break
                }
            }
        } else {
            val statusRes = safeApiCall { api.getGmailSyncStatus() }
            if (statusRes is ApiResult.Success) {
                latestStatus = statusRes.data
            }
        }

        val matchedJobs: List<SyncJobDto> = if (activeJobIds.isNotEmpty() && latestStatus != null) {
            val polledById = latestStatus!!.recentJobs.associateBy { it.id }
            val fallbackById = triggerBody.jobs.associateBy { it.id }
            activeJobIds.mapNotNull { id -> polledById[id] ?: fallbackById[id] }
        } else if (triggerBody.jobs.isNotEmpty()) {
            val polledById = latestStatus?.recentJobs?.associateBy { it.id }.orEmpty()
            triggerBody.jobs.map { polledById[it.id] ?: it }
        } else {
            emptyList()
        }

        val messagesScanned = if (matchedJobs.isNotEmpty()) {
            matchedJobs.sumOf { it.messagesProcessed }
        } else {
            triggerBody.results.sumOf { it.newMessagesInspected }
        }

        val itemsUpserted = if (matchedJobs.isNotEmpty()) {
            matchedJobs.sumOf { it.itemsUpserted }
        } else {
            triggerBody.results.sumOf { it.itemsUpserted }
        }

        val errors = buildList {
            triggerBody.results
                .filter { it.status == "FAILED" && !it.errorMessage.isNullOrBlank() }
                .forEach { add(listOfNotNull(it.gmailEmail, it.errorMessage).joinToString(": ")) }
            matchedJobs
                .filter { it.status == "FAILED" && !it.errorMessage.isNullOrBlank() }
                .forEach { add(it.errorMessage!!) }
        }.distinct()

        val pullOutcome = syncDueItemsIncremental()
        return GmailSyncExecutionReport(
            syncStatus = latestStatus,
            messagesScanned = messagesScanned,
            itemsUpserted = itemsUpserted,
            accountErrors = errors,
            cloudOutcome = pullOutcome
        )
    }

    suspend fun flushPendingLocalMutations(): Int {
        if (sessionManager.currentSession() == null || !networkMonitor.isCurrentlyOnline()) {
            return 0
        }
        val pending = dueItemRepository.getPendingSyncItems()
        var flushed = 0
        val now = System.currentTimeMillis()

        for (item in pending) {
            val cloudId = item.cloudId
            if (cloudId.isNullOrBlank()) {
                dueItemRepository.markSynced(item, item.cloudUpdatedAtMillis, now)
                continue
            }

            when (item.syncState) {
                SyncState.PENDING_DELETE -> {
                    when (val res = safeApiCall { api.deleteDueItem(cloudId) }) {
                        is ApiResult.Success -> {
                            dueItemRepository.removePendingDeleteRow(item.id)
                            flushed++
                        }
                        is ApiResult.Failure -> {
                            if (res.error.httpStatus == 404) {
                                dueItemRepository.removePendingDeleteRow(item.id)
                                flushed++
                            }
                        }
                    }
                }
                SyncState.PENDING_UPDATE -> {
                    val patchReq = UpdateDueItemRequestDto(
                        title = item.title,
                        amount = item.amount,
                        currencySymbol = item.currencySymbol,
                        category = item.category.name,
                        dueDateMs = item.dueDateMillis,
                        clearDueDate = item.dueDateMillis == null,
                        billingCycle = item.billingCycle.name,
                        note = item.note,
                        isPaidOrCompleted = item.isPaidOrCompleted
                    )
                    when (val res = safeApiCall { api.updateDueItem(cloudId, patchReq) }) {
                        is ApiResult.Success -> {
                            val updatedAtMs = DueItemRepository.parseIsoTimestampMillis(res.data.updatedAt) ?: now
                            dueItemRepository.markSynced(item, updatedAtMs, now)
                            flushed++
                        }
                        is ApiResult.Failure -> {
                            if (res.error.httpStatus == 404) {
                                dueItemRepository.removePendingDeleteRow(item.id)
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
        return flushed
    }

    suspend fun pushEntityEditIfConnected(entity: DueItemEntity) {
        val cloudId = entity.cloudId ?: return
        if (sessionManager.currentSession() == null || !networkMonitor.isCurrentlyOnline()) return
        val patchReq = UpdateDueItemRequestDto(
            title = entity.title,
            amount = entity.amount,
            currencySymbol = entity.currencySymbol,
            category = entity.category.name,
            dueDateMs = entity.dueDateMillis,
            clearDueDate = entity.dueDateMillis == null,
            billingCycle = entity.billingCycle.name,
            note = entity.note,
            isPaidOrCompleted = entity.isPaidOrCompleted
        )
        val res = safeApiCall { api.updateDueItem(cloudId, patchReq) }
        if (res is ApiResult.Success) {
            val now = System.currentTimeMillis()
            val updatedMs = DueItemRepository.parseIsoTimestampMillis(res.data.updatedAt) ?: now
            dueItemRepository.markSynced(entity, updatedMs, now)
        }
    }

    suspend fun pushEntityDeleteIfConnected(entity: DueItemEntity?) {
        val target = entity ?: return
        val cloudId = target.cloudId ?: return
        if (sessionManager.currentSession() == null || !networkMonitor.isCurrentlyOnline()) return
        val res = safeApiCall { api.deleteDueItem(cloudId) }
        if (res is ApiResult.Success || (res is ApiResult.Failure && res.error.httpStatus == 404)) {
            dueItemRepository.removePendingDeleteRow(target.id)
        }
    }

    suspend fun registerDeviceTokenIfPossible(
        prefs: NotificationPrefsState,
        fcmTokenOverride: String? = null,
        appVersion: String = "1.0"
    ) {
        if (sessionManager.currentSession() == null || !networkMonitor.isCurrentlyOnline()) return
        val token = fcmTokenOverride?.takeIf { it.isNotBlank() } ?: sessionManager.getFcmToken() ?: return
        if (token.length < 16) return
        safeApiCall {
            api.registerDevice(
                RegisterDeviceRequestDto(
                    fcmToken = token,
                    platform = "ANDROID",
                    appVersion = appVersion,
                    preferences = prefs.toDto()
                )
            )
        }
    }

    suspend fun syncNotificationPreferences(prefs: NotificationPrefsState): ApiResult<Int> {
        if (sessionManager.currentSession() == null) {
            return ApiResult.Success(0)
        }
        if (!networkMonitor.isCurrentlyOnline()) {
            return ApiResult.Failure(offlineException())
        }
        val fcmToken = sessionManager.getFcmToken()
        return when (
            val res = safeApiCall {
                api.updateDevicePreferences(
                    UpdateDevicePreferencesRequestDto(
                        fcmToken = fcmToken,
                        preferences = prefs.toDto()
                    )
                )
            }
        ) {
            is ApiResult.Success -> ApiResult.Success(res.data.updatedDevices)
            is ApiResult.Failure -> res
        }
    }

    private fun NotificationPrefsState.toDto(): DeviceNotificationPreferencesDto {
        return DeviceNotificationPreferencesDto(
            notifyNewBills = notifyNewBills,
            notifyDueReminders = notifyDueReminders,
            notifySyncUpdates = notifySyncUpdates,
            notifyAuthAlerts = notifyAuthAlerts
        )
    }

    private fun offlineException(): BackendApiException {
        return BackendApiException(
            httpStatus = null,
            errorCode = "offline",
            message = "You are offline. Changes are saved locally and will sync when reconnected.",
            isNetworkError = true
        )
    }
}
