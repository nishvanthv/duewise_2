package com.duewise.backend

import com.duewise.backend.db.DatabaseFactory
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlywayMigrationTest {

    /** PostgreSQL loads both folders, but H2 loads only the first, so H2 tests cannot see a clash. */
    @Test
    fun `migration versions are unique across the shared and PostgreSQL folders`() {
        val root = File("src/main/resources/db")
        val versions = listOf("migration", "migration_postgres")
            .flatMap { File(root, it).listFiles().orEmpty().toList() }
            .filter { it.extension == "sql" }
            .map { it.name.substringBefore("__") }
        assertTrue(versions.isNotEmpty(), "No migrations found under ${root.absolutePath}")
        assertEquals(versions.distinct().sorted(), versions.sorted())
    }

    @Test
    fun `flyway V1 migration creates all required tables and constraints`() {
        val config = TestSupport.createTestConfig()
        DatabaseFactory(config.database).use { dbFactory ->
            assertTrue(dbFactory.checkReadiness())

            val expectedTables = listOf(
                "users",
                "gmail_accounts",
                "oauth_states",
                "oauth_credentials",
                "gmail_sync_state",
                "due_items",
                "gmail_message_refs",
                "payment_references",
                "sync_jobs",
                "notification_events",
                "audit_logs",
                "device_registrations",
                "user_refresh_tokens"
            )

            val discoveredTables = mutableSetOf<String>()
            org.jetbrains.exposed.sql.transactions.transaction(dbFactory.database) {
                exec("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE LOWER(TABLE_SCHEMA) = 'public'") { rs ->
                    while (rs.next()) {
                        discoveredTables.add(rs.getString(1).lowercase())
                    }
                }
            }

            expectedTables.forEach { table ->
                assertTrue(
                    table in discoveredTables,
                    "Expected table '$table' to exist after Flyway migrations. Found: $discoveredTables"
                )
            }

            val syncStateColumns = mutableSetOf<String>()
            val notifColumns = mutableSetOf<String>()
            val deviceColumns = mutableSetOf<String>()
            org.jetbrains.exposed.sql.transactions.transaction(dbFactory.database) {
                exec("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE LOWER(TABLE_NAME) = 'gmail_sync_state'") { rs ->
                    while (rs.next()) syncStateColumns.add(rs.getString(1).lowercase())
                }
                exec("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE LOWER(TABLE_NAME) = 'notification_events'") { rs ->
                    while (rs.next()) notifColumns.add(rs.getString(1).lowercase())
                }
                exec("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE LOWER(TABLE_NAME) = 'device_registrations'") { rs ->
                    while (rs.next()) deviceColumns.add(rs.getString(1).lowercase())
                }
            }
            assertTrue("watch_topic_name" in syncStateColumns)
            assertTrue("watch_last_renewed_at" in syncStateColumns)
            assertTrue("last_messages_scanned" in syncStateColumns)
            assertTrue("attempt_count" in notifColumns)
            assertTrue("subscription_name" in notifColumns)
            assertTrue("notify_new_bills" in deviceColumns)
            assertTrue("notify_due_reminders" in deviceColumns)
            assertTrue("notify_sync_updates" in deviceColumns)
            assertTrue("notify_auth_alerts" in deviceColumns)
        }
    }
}
