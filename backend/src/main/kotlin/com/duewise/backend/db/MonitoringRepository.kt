package com.duewise.backend.db

import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.selectAll
import java.time.Instant

data class FleetHealthSnapshot(
    val activeGmailAccounts: Long,
    val reauthRequiredAccounts: Long,
    val watchesExpiringOrMissing: Long,
    val pendingSyncJobs: Long,
    val runningSyncJobs: Long,
    val failedSyncJobs: Long,
    val recentNotificationCounts: Map<String, Long>
)

class MonitoringRepository(private val db: DatabaseFactory) {

    suspend fun getFleetHealthSnapshot(
        watchRenewThreshold: Instant,
        eventLookbackStart: Instant = Instant.now().minusSeconds(86_400L)
    ): FleetHealthSnapshot {
        return db.dbQuerySystem {
            val activeAccounts = GmailAccountsTable
                .selectAll()
                .where { GmailAccountsTable.disconnectedAt.isNull() }
                .toList()

            val activeCount = activeAccounts.size.toLong()
            val reauthCount = activeAccounts.count {
                it[GmailAccountsTable.status] == "REAUTH_REQUIRED"
            }.toLong()

            val activeIds = activeAccounts.map { it[GmailAccountsTable.id] }
            val watchesNeedingAttention = if (activeIds.isEmpty()) {
                0L
            } else {
                GmailSyncStateTable
                    .selectAll()
                    .where {
                        (GmailSyncStateTable.gmailAccountId inList activeIds) and
                            (GmailSyncStateTable.watchExpirationAt.isNull() or
                                (GmailSyncStateTable.watchExpirationAt lessEq watchRenewThreshold))
                    }
                    .count()
            }

            val pendingJobs = SyncJobsTable
                .selectAll()
                .where { SyncJobsTable.status eq "PENDING" }
                .count()
            val runningJobs = SyncJobsTable
                .selectAll()
                .where { SyncJobsTable.status eq "RUNNING" }
                .count()
            val failedJobs = SyncJobsTable
                .selectAll()
                .where { SyncJobsTable.status eq "FAILED" }
                .count()

            val eventCounts = linkedMapOf<String, Long>()
            NotificationEventsTable
                .selectAll()
                .where { NotificationEventsTable.receivedAt greaterEq eventLookbackStart }
                .forEach { row ->
                    val st = row[NotificationEventsTable.status]
                    eventCounts[st] = (eventCounts[st] ?: 0L) + 1L
                }

            FleetHealthSnapshot(
                activeGmailAccounts = activeCount,
                reauthRequiredAccounts = reauthCount,
                watchesExpiringOrMissing = watchesNeedingAttention,
                pendingSyncJobs = pendingJobs,
                runningSyncJobs = runningJobs,
                failedSyncJobs = failedJobs,
                recentNotificationCounts = eventCounts
            )
        }
    }
}
