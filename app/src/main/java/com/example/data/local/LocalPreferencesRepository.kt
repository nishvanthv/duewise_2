package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Currency
import java.util.Locale

private val Context.dueWisePrefs: DataStore<Preferences> by preferencesDataStore(name = "duewise_local_prefs")

data class NotificationPrefsState(
    val notifyNewBills: Boolean = true,
    val notifyDueReminders: Boolean = true,
    val notifySyncUpdates: Boolean = false,
    val notifyAuthAlerts: Boolean = true
)

data class LocalPrefsState(
    val linkedGmailAccounts: List<String> = emptyList(),
    val allInboxScanEnabled: Boolean = true,
    val lastScanMillis: Long? = null,
    val lastScanSummary: String? = null,
    val defaultCurrencySymbol: String = defaultDeviceCurrencySymbol(),
    val parserVersion: Int = 0,
    val notificationPrefs: NotificationPrefsState = NotificationPrefsState()
)

private fun defaultDeviceCurrencySymbol(): String {
    return runCatching {
        val locale = Locale.getDefault()
        val symbol = Currency.getInstance(locale).symbol
        if (symbol.length <= 2) symbol else "₹"
    }.getOrDefault("₹")
}

class LocalPreferencesRepository(private val context: Context) {
    private object Keys {
        val LINKED_GMAIL_ACCOUNTS = stringSetPreferencesKey("linked_gmail_accounts")
        val ALL_INBOX_SCAN_ENABLED = booleanPreferencesKey("all_inbox_scan_enabled")
        val LAST_SCAN_MILLIS = longPreferencesKey("last_scan_millis")
        val LAST_SCAN_SUMMARY = stringPreferencesKey("last_scan_summary")
        val DEFAULT_CURRENCY = stringPreferencesKey("default_currency_symbol")
        val PARSER_VERSION = intPreferencesKey("parser_version")
        val NOTIFY_NEW_BILLS = booleanPreferencesKey("notify_new_bills")
        val NOTIFY_DUE_REMINDERS = booleanPreferencesKey("notify_due_reminders")
        val NOTIFY_SYNC_UPDATES = booleanPreferencesKey("notify_sync_updates")
        val NOTIFY_AUTH_ALERTS = booleanPreferencesKey("notify_auth_alerts")
    }

    val prefsFlow: Flow<LocalPrefsState> = context.dueWisePrefs.data.map { prefs ->
        LocalPrefsState(
            linkedGmailAccounts = prefs[Keys.LINKED_GMAIL_ACCOUNTS]?.sorted().orEmpty(),
            allInboxScanEnabled = prefs[Keys.ALL_INBOX_SCAN_ENABLED] ?: true,
            lastScanMillis = prefs[Keys.LAST_SCAN_MILLIS],
            lastScanSummary = prefs[Keys.LAST_SCAN_SUMMARY],
            defaultCurrencySymbol = prefs[Keys.DEFAULT_CURRENCY] ?: defaultDeviceCurrencySymbol(),
            parserVersion = prefs[Keys.PARSER_VERSION] ?: 0,
            notificationPrefs = NotificationPrefsState(
                notifyNewBills = prefs[Keys.NOTIFY_NEW_BILLS] ?: true,
                notifyDueReminders = prefs[Keys.NOTIFY_DUE_REMINDERS] ?: true,
                notifySyncUpdates = prefs[Keys.NOTIFY_SYNC_UPDATES] ?: false,
                notifyAuthAlerts = prefs[Keys.NOTIFY_AUTH_ALERTS] ?: true
            )
        )
    }

    suspend fun addLinkedGmailAccount(email: String) {
        val normalized = email.trim()
        if (normalized.isBlank()) return
        context.dueWisePrefs.edit { prefs ->
            val current = prefs[Keys.LINKED_GMAIL_ACCOUNTS]?.toMutableSet() ?: mutableSetOf()
            current.add(normalized)
            prefs[Keys.LINKED_GMAIL_ACCOUNTS] = current
        }
    }

    suspend fun removeLinkedGmailAccount(email: String) {
        context.dueWisePrefs.edit { prefs ->
            val current = prefs[Keys.LINKED_GMAIL_ACCOUNTS]?.toMutableSet() ?: return@edit
            current.remove(email)
            if (current.isEmpty()) {
                prefs.remove(Keys.LINKED_GMAIL_ACCOUNTS)
            } else {
                prefs[Keys.LINKED_GMAIL_ACCOUNTS] = current
            }
        }
    }

    suspend fun setAllInboxScanEnabled(enabled: Boolean) {
        context.dueWisePrefs.edit { prefs ->
            prefs[Keys.ALL_INBOX_SCAN_ENABLED] = enabled
        }
    }

    suspend fun recordScanCompleted(timestampMillis: Long, summary: String) {
        context.dueWisePrefs.edit { prefs ->
            prefs[Keys.LAST_SCAN_MILLIS] = timestampMillis
            prefs[Keys.LAST_SCAN_SUMMARY] = summary
        }
    }

    suspend fun setDefaultCurrencySymbol(symbol: String) {
        context.dueWisePrefs.edit { prefs ->
            prefs[Keys.DEFAULT_CURRENCY] = symbol
        }
    }

    suspend fun setParserVersion(version: Int) {
        context.dueWisePrefs.edit { prefs ->
            prefs[Keys.PARSER_VERSION] = version
        }
    }

    suspend fun setNotificationPreferences(updated: NotificationPrefsState) {
        context.dueWisePrefs.edit { prefs ->
            prefs[Keys.NOTIFY_NEW_BILLS] = updated.notifyNewBills
            prefs[Keys.NOTIFY_DUE_REMINDERS] = updated.notifyDueReminders
            prefs[Keys.NOTIFY_SYNC_UPDATES] = updated.notifySyncUpdates
            prefs[Keys.NOTIFY_AUTH_ALERTS] = updated.notifyAuthAlerts
        }
    }
}
