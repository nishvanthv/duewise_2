package com.duewise.backend.db

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.jetbrains.exposed.sql.insert
import java.time.Instant
import java.util.UUID

class AuditLogRepository(private val db: DatabaseFactory) {

    suspend fun record(
        userId: UUID?,
        gmailAccountId: UUID? = null,
        action: String,
        actor: String,
        ipAddress: String? = null,
        metadataJson: String? = null
    ) {
        val now = Instant.now()
        // Written before a tenant is known (failed sign-ins) and by workers, so it needs
        // system scope: FORCE ROW LEVEL SECURITY rejects an insert with no scope at all.
        db.dbQuerySystem {
            AuditLogsTable.insert {
                it[id] = UUID.randomUUID()
                it[AuditLogsTable.userId] = userId
                it[AuditLogsTable.gmailAccountId] = gmailAccountId
                it[AuditLogsTable.action] = action.take(64)
                it[AuditLogsTable.actor] = actor.take(64)
                it[AuditLogsTable.ipAddress] = ipAddress?.take(64)
                it[AuditLogsTable.metadataJson] = metadataJson
                it[createdAt] = now
            }
        }
    }

    companion object {
        fun buildMetadata(vararg fields: Pair<String, Any?>): String {
            return buildJsonObject {
                for ((key, value) in fields) {
                    when (value) {
                        null -> put(key, JsonNull)
                        is Boolean -> put(key, JsonPrimitive(value))
                        is Number -> put(key, JsonPrimitive(value))
                        else -> put(key, JsonPrimitive(value.toString()))
                    }
                }
            }.toString()
        }
    }
}
