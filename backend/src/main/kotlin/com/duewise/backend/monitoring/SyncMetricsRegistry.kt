package com.duewise.backend.monitoring

import com.duewise.backend.db.FleetHealthSnapshot
import java.util.concurrent.atomic.LongAdder

data class SyncRuntimeMetricsSnapshot(
    val webhooksReceived: Long,
    val webhooksProcessed: Long,
    val webhooksDuplicateIgnored: Long,
    val webhooksStaleIgnored: Long,
    val webhooksUnauthorized: Long,
    val webhooksFailed: Long,
    val historySyncsSucceeded: Long,
    val historySyncsFailed: Long,
    val historyExpiredRecoveries: Long,
    val historyMessagesScanned: Long,
    val historyItemsUpserted: Long,
    val watchesRegistered: Long,
    val watchesRenewed: Long,
    val watchesFailed: Long,
    val syncJobRetriesScheduled: Long,
    val syncJobsDeadLettered: Long
)

class SyncMetricsRegistry {
    private val webhooksReceived = LongAdder()
    private val webhooksProcessed = LongAdder()
    private val webhooksDuplicateIgnored = LongAdder()
    private val webhooksStaleIgnored = LongAdder()
    private val webhooksUnauthorized = LongAdder()
    private val webhooksFailed = LongAdder()

    private val historySyncsSucceeded = LongAdder()
    private val historySyncsFailed = LongAdder()
    private val historyExpiredRecoveries = LongAdder()
    private val historyMessagesScanned = LongAdder()
    private val historyItemsUpserted = LongAdder()

    private val watchesRegistered = LongAdder()
    private val watchesRenewed = LongAdder()
    private val watchesFailed = LongAdder()

    private val syncJobRetriesScheduled = LongAdder()
    private val syncJobsDeadLettered = LongAdder()

    fun incWebhookReceived() = webhooksReceived.increment()
    fun incWebhookProcessed() = webhooksProcessed.increment()
    fun incWebhookDuplicateIgnored() = webhooksDuplicateIgnored.increment()
    fun incWebhookStaleIgnored() = webhooksStaleIgnored.increment()
    fun incWebhookUnauthorized() = webhooksUnauthorized.increment()
    fun incWebhookFailed() = webhooksFailed.increment()

    fun incHistorySyncSucceeded(messagesScanned: Int, itemsUpserted: Int) {
        historySyncsSucceeded.increment()
        if (messagesScanned > 0) historyMessagesScanned.add(messagesScanned.toLong())
        if (itemsUpserted > 0) historyItemsUpserted.add(itemsUpserted.toLong())
    }

    fun incHistorySyncFailed() = historySyncsFailed.increment()
    fun incHistoryExpiredRecovery() = historyExpiredRecoveries.increment()

    fun incWatchRegistered() = watchesRegistered.increment()
    fun incWatchRenewed() = watchesRenewed.increment()
    fun incWatchFailed() = watchesFailed.increment()

    fun incSyncJobRetryScheduled() = syncJobRetriesScheduled.increment()
    fun incSyncJobDeadLettered() = syncJobsDeadLettered.increment()

    fun snapshot(): SyncRuntimeMetricsSnapshot {
        return SyncRuntimeMetricsSnapshot(
            webhooksReceived = webhooksReceived.sum(),
            webhooksProcessed = webhooksProcessed.sum(),
            webhooksDuplicateIgnored = webhooksDuplicateIgnored.sum(),
            webhooksStaleIgnored = webhooksStaleIgnored.sum(),
            webhooksUnauthorized = webhooksUnauthorized.sum(),
            webhooksFailed = webhooksFailed.sum(),
            historySyncsSucceeded = historySyncsSucceeded.sum(),
            historySyncsFailed = historySyncsFailed.sum(),
            historyExpiredRecoveries = historyExpiredRecoveries.sum(),
            historyMessagesScanned = historyMessagesScanned.sum(),
            historyItemsUpserted = historyItemsUpserted.sum(),
            watchesRegistered = watchesRegistered.sum(),
            watchesRenewed = watchesRenewed.sum(),
            watchesFailed = watchesFailed.sum(),
            syncJobRetriesScheduled = syncJobRetriesScheduled.sum(),
            syncJobsDeadLettered = syncJobsDeadLettered.sum()
        )
    }

    fun toPrometheusText(fleet: FleetHealthSnapshot): String {
        val s = snapshot()
        return buildString {
            appendCounter("duewise_webhooks_received_total", "Total Pub/Sub webhook requests received", s.webhooksReceived)
            appendCounter("duewise_webhooks_processed_total", "Total Pub/Sub notifications processed", s.webhooksProcessed)
            appendCounter("duewise_webhooks_duplicate_ignored_total", "Duplicate Pub/Sub messageIds ignored", s.webhooksDuplicateIgnored)
            appendCounter("duewise_webhooks_stale_ignored_total", "Stale historyId Pub/Sub notifications ignored", s.webhooksStaleIgnored)
            appendCounter("duewise_webhooks_unauthorized_total", "Unauthorized internal webhook/scheduler calls rejected", s.webhooksUnauthorized)
            appendCounter("duewise_webhooks_failed_total", "Pub/Sub webhook deliveries that failed transiently", s.webhooksFailed)
            appendCounter("duewise_history_syncs_succeeded_total", "Gmail History API sync runs succeeded", s.historySyncsSucceeded)
            appendCounter("duewise_history_syncs_failed_total", "Gmail History API sync runs failed", s.historySyncsFailed)
            appendCounter("duewise_history_expired_recoveries_total", "Expired Gmail historyId full-sync recoveries", s.historyExpiredRecoveries)
            appendCounter("duewise_history_messages_scanned_total", "Messages fetched and parsed via incremental history sync", s.historyMessagesScanned)
            appendCounter("duewise_history_items_upserted_total", "Due items created or updated via incremental history sync", s.historyItemsUpserted)
            appendCounter("duewise_watches_registered_total", "Gmail users.watch registrations completed", s.watchesRegistered)
            appendCounter("duewise_watches_renewed_total", "Gmail users.watch automatic renewals completed", s.watchesRenewed)
            appendCounter("duewise_watches_failed_total", "Gmail users.watch registrations or renewals failed", s.watchesFailed)
            appendCounter("duewise_sync_job_retries_scheduled_total", "Sync jobs scheduled for exponential backoff retry", s.syncJobRetriesScheduled)
            appendCounter("duewise_sync_jobs_dead_lettered_total", "Sync jobs permanently failed after max attempts", s.syncJobsDeadLettered)

            appendGauge("duewise_active_gmail_accounts", "Active connected Gmail accounts", fleet.activeGmailAccounts)
            appendGauge("duewise_reauth_required_accounts", "Gmail accounts requiring user re-authorization", fleet.reauthRequiredAccounts)
            appendGauge("duewise_watches_expiring_soon", "Active Gmail watches missing or expiring within threshold", fleet.watchesExpiringOrMissing)
            appendGauge("duewise_pending_sync_jobs", "Pending retry/queued sync jobs", fleet.pendingSyncJobs)
            appendGauge("duewise_failed_sync_jobs", "Failed sync jobs", fleet.failedSyncJobs)
        }
    }

    private fun StringBuilder.appendCounter(name: String, help: String, value: Long) {
        append("# HELP ").append(name).append(' ').append(help).append('\n')
        append("# TYPE ").append(name).append(" counter\n")
        append(name).append(' ').append(value).append('\n')
    }

    private fun StringBuilder.appendGauge(name: String, help: String, value: Long) {
        append("# HELP ").append(name).append(' ').append(help).append('\n')
        append("# TYPE ").append(name).append(" gauge\n")
        append(name).append(' ').append(value).append('\n')
    }
}
