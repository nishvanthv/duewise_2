package com.example.scanner

import android.content.Context
import com.example.data.local.CapturedNotificationDao
import com.example.data.model.ParsedTransactionCandidate
import com.example.data.model.SourceType
import com.example.service.DueNotificationListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class NotificationScanOutput(
    val notificationsInspected: Int,
    val candidates: List<ParsedTransactionCandidate>
)

class NotificationScanner(
    private val context: Context,
    private val capturedNotificationDao: CapturedNotificationDao
) {
    fun isEnabled(): Boolean = DueNotificationListenerService.isNotificationAccessEnabled(context)

    suspend fun scanNotifications(defaultCurrency: String): NotificationScanOutput =
        withContext(Dispatchers.IO) {
            if (!isEnabled()) return@withContext NotificationScanOutput(0, emptyList())

            val candidates = mutableListOf<ParsedTransactionCandidate>()
            val seenKeys = mutableSetOf<String>()
            var inspected = 0

            // 1. Live active status-bar notifications
            val activeSnapshots = DueNotificationListenerService.getActiveSnapshots(context)
            for (snapshot in activeSnapshots) {
                if (!seenKeys.add(snapshot.key)) continue
                inspected++
                OnDeviceTransactionParser.parse(
                    rawText = snapshot.text,
                    sender = snapshot.title.ifBlank { snapshot.appName },
                    sourceType = SourceType.NOTIFICATION,
                    appDisplayName = snapshot.appName,
                    referenceTimeMillis = snapshot.postedAtMillis,
                    defaultCurrency = defaultCurrency,
                    externalMessageId = snapshot.key
                )?.let { candidates.add(it) }
            }

            // 2. Locally buffered notifications captured by DueNotificationListenerService
            val stored = capturedNotificationDao.getRecentAll()
            val processedIds = mutableListOf<Long>()
            for (item in stored) {
                if (!item.processed) {
                    processedIds.add(item.id)
                }
                if (!seenKeys.add(item.notificationKey)) continue
                inspected++
                OnDeviceTransactionParser.parse(
                    rawText = item.text,
                    sender = item.title.ifBlank { item.appName },
                    sourceType = SourceType.NOTIFICATION,
                    appDisplayName = item.appName,
                    referenceTimeMillis = item.postedAtMillis,
                    defaultCurrency = defaultCurrency,
                    externalMessageId = item.notificationKey
                )?.let { candidates.add(it) }
            }

            if (processedIds.isNotEmpty()) {
                capturedNotificationDao.markProcessed(processedIds)
            }

            // Prune notification buffer older than 30 days to keep local DB lean
            val thirtyDaysAgo = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
            capturedNotificationDao.pruneOlderThan(thirtyDaysAgo)

            NotificationScanOutput(notificationsInspected = inspected, candidates = candidates)
        }
}
