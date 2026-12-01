package com.duewise.backend.db

import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.time.Instant
import java.util.UUID

data class DeviceNotificationPreferences(
    val notifyNewBills: Boolean = true,
    val notifyDueReminders: Boolean = true,
    val notifySyncUpdates: Boolean = false,
    val notifyAuthAlerts: Boolean = true
)

data class DeviceRegistrationRecord(
    val id: UUID,
    val userId: UUID,
    val fcmToken: String,
    val platform: String,
    val appVersion: String,
    val preferences: DeviceNotificationPreferences,
    val lastSeenAt: Instant,
    val revokedAt: Instant?,
    val createdAt: Instant
)

class DeviceRepository(private val db: DatabaseFactory) {

    suspend fun upsertDevice(
        userId: UUID,
        fcmToken: String,
        platform: String,
        appVersion: String,
        preferences: DeviceNotificationPreferences
    ): DeviceRegistrationRecord {
        val cleanToken = fcmToken.trim().take(512)
        val cleanPlatform = platform.trim().uppercase().take(32).ifBlank { "ANDROID" }
        val cleanAppVersion = appVersion.trim().take(32)
        val now = Instant.now()

        return db.dbQuery(userId) {
            val existing = DeviceRegistrationsTable
                .selectAll()
                .where { DeviceRegistrationsTable.fcmToken eq cleanToken }
                .singleOrNull()

            val recordId = if (existing == null) {
                val id = UUID.randomUUID()
                DeviceRegistrationsTable.insert {
                    it[DeviceRegistrationsTable.id] = id
                    it[DeviceRegistrationsTable.userId] = userId
                    it[DeviceRegistrationsTable.fcmToken] = cleanToken
                    it[DeviceRegistrationsTable.platform] = cleanPlatform
                    it[DeviceRegistrationsTable.appVersion] = cleanAppVersion
                    it[notifyNewBills] = preferences.notifyNewBills
                    it[notifyDueReminders] = preferences.notifyDueReminders
                    it[notifySyncUpdates] = preferences.notifySyncUpdates
                    it[notifyAuthAlerts] = preferences.notifyAuthAlerts
                    it[lastSeenAt] = now
                    it[revokedAt] = null
                    it[createdAt] = now
                }
                id
            } else {
                val id = existing[DeviceRegistrationsTable.id]
                DeviceRegistrationsTable.update({ DeviceRegistrationsTable.id eq id }) {
                    it[DeviceRegistrationsTable.userId] = userId
                    it[DeviceRegistrationsTable.platform] = cleanPlatform
                    it[DeviceRegistrationsTable.appVersion] = cleanAppVersion
                    it[notifyNewBills] = preferences.notifyNewBills
                    it[notifyDueReminders] = preferences.notifyDueReminders
                    it[notifySyncUpdates] = preferences.notifySyncUpdates
                    it[notifyAuthAlerts] = preferences.notifyAuthAlerts
                    it[lastSeenAt] = now
                    it[revokedAt] = null
                }
                id
            }

            DeviceRegistrationsTable
                .selectAll()
                .where { DeviceRegistrationsTable.id eq recordId }
                .single()
                .toRecord()
        }
    }

    suspend fun updatePreferences(
        userId: UUID,
        preferences: DeviceNotificationPreferences,
        fcmToken: String? = null
    ): Int {
        val now = Instant.now()
        return db.dbQuery(userId) {
            DeviceRegistrationsTable.update(
                where = {
                    val base = (DeviceRegistrationsTable.userId eq userId) and
                        DeviceRegistrationsTable.revokedAt.isNull()
                    if (!fcmToken.isNullOrBlank()) {
                        base and (DeviceRegistrationsTable.fcmToken eq fcmToken.trim())
                    } else {
                        base
                    }
                }
            ) {
                it[notifyNewBills] = preferences.notifyNewBills
                it[notifyDueReminders] = preferences.notifyDueReminders
                it[notifySyncUpdates] = preferences.notifySyncUpdates
                it[notifyAuthAlerts] = preferences.notifyAuthAlerts
                it[lastSeenAt] = now
            }
        }
    }

    suspend fun revokeDeviceToken(userId: UUID, fcmToken: String): Boolean {
        val clean = fcmToken.trim()
        if (clean.isBlank()) return false
        val now = Instant.now()
        val updated = db.dbQuery(userId) {
            DeviceRegistrationsTable.update(
                where = {
                    (DeviceRegistrationsTable.userId eq userId) and
                        (DeviceRegistrationsTable.fcmToken eq clean) and
                        DeviceRegistrationsTable.revokedAt.isNull()
                }
            ) {
                it[revokedAt] = now
            }
        }
        return updated > 0
    }

    suspend fun revokeTokenGlobally(fcmToken: String) {
        val now = Instant.now()
        db.dbQuerySystem {
            DeviceRegistrationsTable.update(
                where = {
                    (DeviceRegistrationsTable.fcmToken eq fcmToken) and
                        DeviceRegistrationsTable.revokedAt.isNull()
                }
            ) {
                it[revokedAt] = now
            }
        }
    }

    suspend fun revokeAllForUser(userId: UUID) {
        val now = Instant.now()
        db.dbQuerySystem {
            DeviceRegistrationsTable.update(
                where = {
                    (DeviceRegistrationsTable.userId eq userId) and
                        DeviceRegistrationsTable.revokedAt.isNull()
                }
            ) {
                it[revokedAt] = now
            }
        }
    }

    suspend fun listActiveDevicesForUser(userId: UUID): List<DeviceRegistrationRecord> {
        return db.dbQuery(userId) {
            DeviceRegistrationsTable
                .selectAll()
                .where {
                    (DeviceRegistrationsTable.userId eq userId) and
                        DeviceRegistrationsTable.revokedAt.isNull()
                }
                .map { it.toRecord() }
        }
    }

    private fun ResultRow.toRecord(): DeviceRegistrationRecord {
        return DeviceRegistrationRecord(
            id = this[DeviceRegistrationsTable.id],
            userId = this[DeviceRegistrationsTable.userId],
            fcmToken = this[DeviceRegistrationsTable.fcmToken],
            platform = this[DeviceRegistrationsTable.platform],
            appVersion = this[DeviceRegistrationsTable.appVersion],
            preferences = DeviceNotificationPreferences(
                notifyNewBills = this[DeviceRegistrationsTable.notifyNewBills],
                notifyDueReminders = this[DeviceRegistrationsTable.notifyDueReminders],
                notifySyncUpdates = this[DeviceRegistrationsTable.notifySyncUpdates],
                notifyAuthAlerts = this[DeviceRegistrationsTable.notifyAuthAlerts]
            ),
            lastSeenAt = this[DeviceRegistrationsTable.lastSeenAt],
            revokedAt = this[DeviceRegistrationsTable.revokedAt],
            createdAt = this[DeviceRegistrationsTable.createdAt]
        )
    }
}
