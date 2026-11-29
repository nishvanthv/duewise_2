package com.example.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.data.local.CapturedNotificationEntity
import com.example.data.local.DueWiseDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

data class NotificationSnapshot(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val postedAtMillis: Long
)

class DueNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = WeakReference(this)
    }

    override fun onListenerDisconnected() {
        activeInstance = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        activeInstance = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val statusBarNotif = sbn ?: return
        val pkg = statusBarNotif.packageName ?: return
        if (pkg == applicationContext.packageName || pkg == "android" || pkg == "com.android.systemui") {
            return
        }

        val snapshot = extractSnapshot(applicationContext, statusBarNotif) ?: return
        if (snapshot.title.isBlank() && snapshot.text.isBlank()) return

        serviceScope.launch {
            runCatching {
                val dao = DueWiseDatabase.getInstance(applicationContext).capturedNotificationDao()
                dao.upsert(
                    CapturedNotificationEntity(
                        notificationKey = snapshot.key,
                        packageName = snapshot.packageName,
                        appName = snapshot.appName,
                        title = snapshot.title,
                        text = snapshot.text,
                        postedAtMillis = snapshot.postedAtMillis,
                        processed = false
                    )
                )
            }
        }
    }

    companion object {
        @Volatile
        private var activeInstance: WeakReference<DueNotificationListenerService>? = null

        fun isNotificationAccessEnabled(context: Context): Boolean {
            val enabledListeners = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val component = ComponentName(context, DueNotificationListenerService::class.java)
            return enabledListeners.split(":").any { entry ->
                ComponentName.unflattenFromString(entry) == component ||
                    entry.contains(context.packageName)
            }
        }

        fun getActiveSnapshots(context: Context): List<NotificationSnapshot> {
            val service = activeInstance?.get() ?: return emptyList()
            val active = runCatching { service.activeNotifications }.getOrNull() ?: return emptyList()
            return active.mapNotNull { sbn ->
                val pkg = sbn.packageName ?: return@mapNotNull null
                if (pkg == context.packageName || pkg == "android" || pkg == "com.android.systemui") {
                    return@mapNotNull null
                }
                extractSnapshot(context, sbn)
            }
        }

        private fun extractSnapshot(
            context: Context,
            sbn: StatusBarNotification
        ): NotificationSnapshot? {
            val extras = sbn.notification?.extras ?: return null
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            val baseText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotBlank() } }
                .orEmpty()
            val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

            val primaryBody = bigText.ifBlank { baseText }
            val combinedText = linkedSetOf<String>().apply {
                if (title.isNotBlank()) add(title)
                if (primaryBody.isNotBlank()) add(primaryBody)
                textLines.forEach { add(it) }
                if (subText.isNotBlank()) add(subText)
            }.joinToString("\n")

            if (combinedText.isBlank()) return null

            val appName = resolveAppName(context.packageManager, sbn.packageName)
            return NotificationSnapshot(
                key = "${sbn.key}_${sbn.postTime}",
                packageName = sbn.packageName,
                appName = appName,
                title = title,
                text = combinedText,
                postedAtMillis = sbn.postTime
            )
        }

        private fun resolveAppName(pm: PackageManager, packageName: String): String {
            return runCatching {
                val info = pm.getApplicationInfo(packageName, 0)
                pm.getApplicationLabel(info).toString()
            }.getOrDefault(
                packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
            )
        }
    }
}
