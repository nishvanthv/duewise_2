package com.example.notifications

import android.annotation.SuppressLint
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.local.NotificationPrefsState

enum class PushEventType {
    NEW_BILLS_DETECTED,
    SYNC_COMPLETED,
    DUE_REMINDER,
    GMAIL_AUTH_ERROR,
    GMAIL_ACCOUNT_CONNECTED,
    GMAIL_ACCOUNT_DISCONNECTED
}

data class PushNotificationPayload(
    val eventType: PushEventType,
    val accountId: String? = null,
    val itemsUpserted: Int = 0,
    val messagesScanned: Int = 0,
    val dueCount: Int = 0,
    val errorCode: String? = null
)

data class NotificationDisplayContent(
    val channelId: String,
    val notificationId: Int,
    val title: String,
    val body: String
)

object NotificationHelper {
    const val CHANNEL_NEW_BILLS = "duewise_new_bills"
    const val CHANNEL_DUE_REMINDERS = "duewise_due_reminders"
    const val CHANNEL_SYNC_UPDATES = "duewise_sync_updates"
    const val CHANNEL_AUTH_ALERTS = "duewise_auth_alerts"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        val channels = listOf(
            NotificationChannel(
                CHANNEL_NEW_BILLS,
                "New Bills & Subscriptions",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts when DueWise detects new bills, renewals, or COD orders."
            },
            NotificationChannel(
                CHANNEL_DUE_REMINDERS,
                "Due Date Reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Reminders for bills or subscriptions due within the next 48 hours."
            },
            NotificationChannel(
                CHANNEL_SYNC_UPDATES,
                "Sync Status Updates",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background Gmail sync completion and connection updates."
            },
            NotificationChannel(
                CHANNEL_AUTH_ALERTS,
                "Gmail Connection Alerts",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Alerts when a connected Gmail inbox needs re-authorization."
            }
        )
        manager.createNotificationChannels(channels)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun parsePayload(data: Map<String, String>): PushNotificationPayload? {
        val rawType = data["eventType"]?.trim() ?: return null
        val type = runCatching { PushEventType.valueOf(rawType) }.getOrNull() ?: return null
        return PushNotificationPayload(
            eventType = type,
            accountId = data["accountId"]?.takeIf { it.isNotBlank() },
            itemsUpserted = data["itemsUpserted"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            messagesScanned = data["messagesScanned"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            dueCount = data["dueCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            errorCode = data["errorCode"]?.takeIf { it.isNotBlank() }
        )
    }

    fun shouldDisplay(
        payload: PushNotificationPayload,
        prefs: NotificationPrefsState
    ): Boolean {
        return when (payload.eventType) {
            PushEventType.NEW_BILLS_DETECTED -> prefs.notifyNewBills && payload.itemsUpserted > 0
            PushEventType.DUE_REMINDER -> prefs.notifyDueReminders && payload.dueCount > 0
            PushEventType.SYNC_COMPLETED,
            PushEventType.GMAIL_ACCOUNT_CONNECTED,
            PushEventType.GMAIL_ACCOUNT_DISCONNECTED -> prefs.notifySyncUpdates
            PushEventType.GMAIL_AUTH_ERROR -> prefs.notifyAuthAlerts
        }
    }

    fun buildDisplayContent(payload: PushNotificationPayload): NotificationDisplayContent {
        return when (payload.eventType) {
            PushEventType.NEW_BILLS_DETECTED -> NotificationDisplayContent(
                channelId = CHANNEL_NEW_BILLS,
                notificationId = 1001,
                title = if (payload.itemsUpserted == 1) {
                    "New payment detected"
                } else {
                    "${payload.itemsUpserted} new payments detected"
                },
                body = "DueWise synced your inbox and updated your upcoming schedule."
            )
            PushEventType.DUE_REMINDER -> NotificationDisplayContent(
                channelId = CHANNEL_DUE_REMINDERS,
                notificationId = 1002,
                title = if (payload.dueCount == 1) {
                    "1 payment due soon"
                } else {
                    "${payload.dueCount} payments due soon"
                },
                body = "Open DueWise to review upcoming bills and due dates."
            )
            PushEventType.SYNC_COMPLETED -> NotificationDisplayContent(
                channelId = CHANNEL_SYNC_UPDATES,
                notificationId = 1003,
                title = "Gmail sync complete",
                body = "Checked ${payload.messagesScanned} messages via DueWise Cloud."
            )
            PushEventType.GMAIL_ACCOUNT_CONNECTED -> NotificationDisplayContent(
                channelId = CHANNEL_SYNC_UPDATES,
                notificationId = 1004,
                title = "Gmail inbox connected",
                body = "Automatic background sync is now active."
            )
            PushEventType.GMAIL_ACCOUNT_DISCONNECTED -> NotificationDisplayContent(
                channelId = CHANNEL_SYNC_UPDATES,
                notificationId = 1005,
                title = "Gmail inbox disconnected",
                body = "Background sync stopped for the disconnected account."
            )
            PushEventType.GMAIL_AUTH_ERROR -> NotificationDisplayContent(
                channelId = CHANNEL_AUTH_ALERTS,
                notificationId = 1006,
                title = "Gmail reconnection required",
                body = "Tap to reconnect your Gmail inbox so automatic bill detection continues."
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun showNotificationIfAllowed(
        context: Context,
        payload: PushNotificationPayload,
        prefs: NotificationPrefsState
    ): Boolean {
        if (!shouldDisplay(payload, prefs)) return false
        if (!hasNotificationPermission(context)) return false
        ensureChannels(context)

        val content = buildDisplayContent(payload)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("from_notification_event", payload.eventType.name)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            content.notificationId,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, content.channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) return false

        return runCatching {
            NotificationManagerCompat.from(context).notify(content.notificationId, notification)
            true
        }.getOrDefault(false)
    }
}
