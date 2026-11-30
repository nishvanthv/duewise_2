package com.example.notifications

import com.example.data.local.DueItemRepository
import com.example.data.local.DueWiseDatabase
import com.example.data.local.LocalPreferencesRepository
import com.example.data.local.SessionManager
import com.example.data.remote.AndroidNetworkMonitor
import com.example.data.remote.BackendClientFactory
import com.example.data.sync.CloudSyncRepository
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

class DueWiseFirebaseMessagingService : FirebaseMessagingService() {

    private val serviceJob = SupervisorJob()
    private val serviceContext = serviceJob + Dispatchers.IO

    private val trackedClients = mutableListOf<OkHttpClient>()
    private val sessionManager by lazy { SessionManager(applicationContext) }
    private val prefsRepo by lazy { LocalPreferencesRepository(applicationContext) }
    private val networkMonitor by lazy { AndroidNetworkMonitor(applicationContext) }
    private val syncRepo by lazy {
        val db = DueWiseDatabase.getInstance(applicationContext)
        val dueItemRepository = DueItemRepository(db.dueItemDao())
        val api = BackendClientFactory.create(
            sessionManager = sessionManager,
            onClientsCreated = { clients ->
                synchronized(trackedClients) {
                    trackedClients.addAll(clients)
                }
            }
        )
        CloudSyncRepository(api, sessionManager, dueItemRepository, networkMonitor)
    }

    override fun onDestroy() {
        serviceJob.cancel()
        runCatching { networkMonitor.stop() }
        synchronized(trackedClients) {
            trackedClients.forEach { client ->
                runCatching {
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
            trackedClients.clear()
        }
        super.onDestroy()
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        runBlocking(serviceContext) {
            withTimeoutOrNull(10_000L) {
                sessionManager.saveFcmToken(token)
                val prefs = prefsRepo.prefsFlow.first().notificationPrefs
                syncRepo.registerDeviceTokenIfPossible(prefs = prefs, fcmTokenOverride = token)
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val payload = NotificationHelper.parsePayload(message.data) ?: return
        runBlocking(serviceContext) {
            val prefs = prefsRepo.prefsFlow.first().notificationPrefs
            if (payload.eventType == PushEventType.NEW_BILLS_DETECTED ||
                payload.eventType == PushEventType.SYNC_COMPLETED ||
                payload.eventType == PushEventType.DUE_REMINDER
            ) {
                withTimeoutOrNull(15_000L) {
                    syncRepo.syncDueItemsIncremental()
                }
            }
            NotificationHelper.showNotificationIfAllowed(
                context = applicationContext,
                payload = payload,
                prefs = prefs
            )
        }
    }
}
