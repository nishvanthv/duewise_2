package com.example

import android.content.ContentValues
import android.database.Cursor
import android.os.CancellationSignal
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import com.example.data.local.AesGcmJvmTokenCipher
import com.example.data.local.DueItemDao
import com.example.data.local.DueItemEntity
import com.example.data.local.DueItemRepository
import com.example.data.local.DueWiseDatabase
import com.example.data.local.InMemorySessionBackingStore
import com.example.data.local.SessionManager
import com.example.data.local.SyncState
import com.example.data.local.UserSession
import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.data.model.SourceType
import com.example.data.remote.ApiResult
import com.example.data.remote.BackendClientFactory
import com.example.data.remote.FakeNetworkMonitor
import com.example.data.sync.CloudSyncOutcome
import com.example.data.sync.CloudSyncRepository
import com.example.scanner.OnDeviceTransactionParser
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.sql.DriverManager
import java.util.Locale

class RoomMigrationAndCloudSyncTest {

    @Test
    fun `MIGRATION_2_3 upgrades v2 SQLite schema non-destructively preserving all existing rows`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { st ->
                st.execute(
                    """
                    CREATE TABLE due_items (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        title TEXT NOT NULL,
                        amount REAL NOT NULL,
                        currencySymbol TEXT NOT NULL,
                        category TEXT NOT NULL,
                        dueDateMillis INTEGER,
                        billingCycle TEXT NOT NULL,
                        sourceType TEXT NOT NULL,
                        sourceSender TEXT NOT NULL,
                        rawSnippet TEXT NOT NULL,
                        note TEXT NOT NULL,
                        isPaidOrCompleted INTEGER NOT NULL,
                        sourceFingerprint TEXT NOT NULL,
                        createdAtMillis INTEGER NOT NULL,
                        referenceKeys TEXT NOT NULL,
                        mergedCount INTEGER NOT NULL,
                        sourceBadges TEXT NOT NULL,
                        seenMessageKeys TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                st.execute(
                    """
                    INSERT INTO due_items (
                        title, amount, currencySymbol, category, dueDateMillis, billingCycle,
                        sourceType, sourceSender, rawSnippet, note, isPaidOrCompleted,
                        sourceFingerprint, createdAtMillis, referenceKeys, mergedCount,
                        sourceBadges, seenMessageKeys
                    ) VALUES (
                        'Spotify Duo', 149.0, '₹', 'SUBSCRIPTION', 1797000000000, 'MONTHLY',
                        'SMS', 'VK-SPOTFY', 'Spotify mandate', '', 0,
                        'fp_v2_spotify', 1795000000000, 'TX:MANDATE1', 1,
                        'SMS', 'fp_v2_spotify:SMS:1795000000000'
                    )
                    """.trimIndent()
                )
            }

            DueWiseDatabase.MIGRATION_2_3.migrate(JdbcSupportSqliteDatabase(conn))

            conn.createStatement().use { st ->
                st.executeQuery("SELECT title, amount, syncState, isDeletedLocally, cloudId, gmailAccountId FROM due_items").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Spotify Duo", rs.getString("title"))
                    assertEquals(149.0, rs.getDouble("amount"), 0.001)
                    assertEquals("LOCAL_ONLY", rs.getString("syncState"))
                    assertEquals(0, rs.getInt("isDeletedLocally"))
                    assertNull(rs.getString("cloudId"))
                    assertNull(rs.getString("gmailAccountId"))
                    assertFalse(rs.next())
                }

                val indexes = mutableSetOf<String>()
                st.executeQuery("SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='due_items'").use { rs ->
                    while (rs.next()) indexes.add(rs.getString(1))
                }
                assertTrue("index_due_items_cloudId" in indexes)
                assertTrue("index_due_items_syncState" in indexes)
            }
        }
    }

    @Test
    fun `CloudSyncRepository paginates, deduplicates cross-source SMS and cloud Gmail, flushes offline edits, and handles disconnect purge`() = runTest {
        val dao = InMemoryDueItemDao()
        val repo = DueItemRepository(dao)

        // Pre-existing local SMS item for HDFC Credit Card (matching TX:STMT99881)
        val smsCandidate = OnDeviceTransactionParser.parse(
            rawText = "HDFC Credit Card statement #STMT-99881 Total Amount Due ₹18,450.50 due on 05 Dec 2026.",
            sender = "HDFCBK",
            sourceType = SourceType.SMS,
            referenceTimeMillis = 1_795_500_000_000L
        )!!
        repo.insertParsedCandidates(listOf(smsCandidate))
        assertEquals(1, dao.getAllItemsOnce().size)

        val serverItems = linkedMapOf(
            "cloud-hdfc-1" to """
                {
                  "id": "cloud-hdfc-1",
                  "gmailAccountId": "acct-1",
                  "title": "HDFC Credit Card",
                  "amount": 18450.5,
                  "currencySymbol": "₹",
                  "category": "BILL",
                  "dueDateMs": 1796472000000,
                  "billingCycle": "MONTHLY",
                  "sourceType": "GMAIL",
                  "sourceSender": "alerts@hdfcbank.net",
                  "note": "Statement #STMT-99881",
                  "isPaidOrCompleted": false,
                  "sourceFingerprint": "gmail_hdfc_99881",
                  "mergedCount": 1,
                  "sourceBadges": ["GMAIL"],
                  "referenceKeys": ["TX:STMT99881"],
                  "createdAt": "2026-11-28T10:00:00Z",
                  "updatedAt": "2026-11-28T10:00:00Z",
                  "deletedAt": null
                }
            """.trimIndent(),
            "cloud-netflix-2" to """
                {
                  "id": "cloud-netflix-2",
                  "gmailAccountId": "acct-2",
                  "title": "Netflix",
                  "amount": 649.0,
                  "currencySymbol": "₹",
                  "category": "SUBSCRIPTION",
                  "dueDateMs": 1797336000000,
                  "billingCycle": "MONTHLY",
                  "sourceType": "GMAIL",
                  "sourceSender": "info@mailer.netflix.com",
                  "note": "Monthly plan",
                  "isPaidOrCompleted": false,
                  "sourceFingerprint": "gmail_netflix_649",
                  "mergedCount": 1,
                  "sourceBadges": ["GMAIL"],
                  "referenceKeys": ["TX:NFLX123"],
                  "createdAt": "2026-11-28T10:05:00Z",
                  "updatedAt": "2026-11-28T10:05:00Z",
                  "deletedAt": null
                }
            """.trimIndent()
        )
        var patchedId: String? = null
        var deletedId: String? = null
        var deltaSoftDeleted = false
        var lastUpdatedAfterQuery: String? = null

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/due-items") { ex ->
            val path = ex.requestURI.path
            val query = ex.requestURI.rawQuery.orEmpty()
            when {
                ex.requestMethod == "GET" && path == "/due-items" -> {
                    val updatedAfterParam = query.split("&")
                        .firstOrNull { it.startsWith("updatedAfter=") }
                        ?.substringAfter("updatedAfter=")
                    lastUpdatedAfterQuery = updatedAfterParam
                    val list = if (updatedAfterParam != null && deltaSoftDeleted) {
                        listOf(
                            """
                            {
                              "id": "cloud-netflix-2",
                              "gmailAccountId": "acct-2",
                              "title": "Netflix",
                              "amount": 649.0,
                              "currencySymbol": "₹",
                              "category": "SUBSCRIPTION",
                              "dueDateMs": 1797336000000,
                              "billingCycle": "MONTHLY",
                              "sourceType": "GMAIL",
                              "sourceSender": "info@mailer.netflix.com",
                              "note": "Monthly plan",
                              "isPaidOrCompleted": false,
                              "sourceFingerprint": "gmail_netflix_649",
                              "mergedCount": 1,
                              "sourceBadges": ["GMAIL"],
                              "referenceKeys": ["TX:NFLX123"],
                              "createdAt": "2026-11-28T10:05:00Z",
                              "updatedAt": "2026-11-29T12:00:00Z",
                              "deletedAt": "2026-11-29T12:00:00Z"
                            }
                            """.trimIndent()
                        )
                    } else if (updatedAfterParam == null) {
                        serverItems.values.toList()
                    } else {
                        emptyList()
                    }
                    val body = """{"items":[${list.joinToString(",")}],"count":${list.size},"serverTime":"2026-11-29T10:00:00Z"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                ex.requestMethod == "PATCH" && path.startsWith("/due-items/") -> {
                    patchedId = path.removePrefix("/due-items/")
                    val body = """
                        {
                          "id": "$patchedId",
                          "gmailAccountId": "acct-1",
                          "title": "HDFC Credit Card",
                          "amount": 18450.5,
                          "currencySymbol": "₹",
                          "category": "BILL",
                          "dueDateMs": 1796472000000,
                          "billingCycle": "MONTHLY",
                          "sourceType": "GMAIL",
                          "sourceSender": "alerts@hdfcbank.net",
                          "note": "Statement #STMT-99881",
                          "isPaidOrCompleted": true,
                          "sourceFingerprint": "gmail_hdfc_99881",
                          "mergedCount": 1,
                          "sourceBadges": ["GMAIL"],
                          "referenceKeys": ["TX:STMT99881"],
                          "createdAt": "2026-11-28T10:00:00Z",
                          "updatedAt": "2026-11-29T11:00:00Z",
                          "deletedAt": null
                        }
                    """.trimIndent().toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                ex.requestMethod == "DELETE" && path.startsWith("/due-items/") -> {
                    deletedId = path.removePrefix("/due-items/")
                    val body = """{"id":"$deletedId","deleted":true}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                else -> ex.sendResponseHeaders(404, 0)
            }
        }

        server.createContext("/gmail/accounts/acct-1") { ex ->
            val body = """{"accountId":"acct-1","gmailEmail":"alice@gmail.com","status":"DISCONNECTED","softDeletedDueItems":1,"googleTokenRevoked":true}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/"
            val sessionManager = SessionManager(InMemorySessionBackingStore(), AesGcmJvmTokenCipher())
            sessionManager.saveSession(
                UserSession(
                    userId = "user-1",
                    email = "alice@example.com",
                    accessToken = "valid-jwt",
                    refreshToken = "valid-refresh"
                )
            )
            val networkMonitor = FakeNetworkMonitor(initialOnline = true)
            val api = BackendClientFactory.create(
                sessionManager = sessionManager,
                baseUrl = baseUrl,
                allowLoopbackCleartext = true
            )
            val syncRepo = CloudSyncRepository(api, sessionManager, repo, networkMonitor)

            // 1. Full pull clubs cloud HDFC with local SMS HDFC -> total 2 items, not 3!
            val firstSync = syncRepo.syncDueItemsIncremental()
            assertTrue(firstSync is CloudSyncOutcome.Synced)
            val itemsAfterPull = dao.getAllItemsOnce()
            assertEquals(2, itemsAfterPull.size)

            val hdfc = itemsAfterPull.first { it.cloudId == "cloud-hdfc-1" }
            assertTrue(hdfc.sourceBadges.contains("SMS"))
            assertTrue(hdfc.sourceBadges.contains("GMAIL"))
            assertEquals(SyncState.SYNCED, hdfc.syncState)
            assertEquals("2026-11-29T10:00:00Z", sessionManager.currentSession()?.lastCloudSyncIso)

            // 2. Go offline, mark HDFC paid & verify PENDING_UPDATE offline flush!
            networkMonitor.setOnline(false)
            val offlineResult = syncRepo.syncDueItemsIncremental()
            assertTrue(offlineResult is CloudSyncOutcome.OfflineCached)

            val updatedOffline = repo.toggleCompletedWithSync(hdfc, true)
            assertEquals(SyncState.PENDING_UPDATE, updatedOffline.syncState)

            // 3. Reconnect -> flush pushes PATCH /due-items/cloud-hdfc-1 and clears PENDING_UPDATE
            networkMonitor.setOnline(true)
            val reconnectSync = syncRepo.syncDueItemsIncremental() as CloudSyncOutcome.Synced
            assertEquals(1, reconnectSync.flushedPendingCount)
            assertEquals("cloud-hdfc-1", patchedId)
            assertNotNull(lastUpdatedAfterQuery)
            assertEquals(SyncState.SYNCED, dao.findByCloudId("cloud-hdfc-1")?.syncState)

            // 4. Incremental delta soft-delete removes Netflix from Room
            deltaSoftDeleted = true
            val deltaRes = syncRepo.syncDueItemsIncremental() as CloudSyncOutcome.Synced
            assertEquals(1, deltaRes.reconcileSummary.deletedCount)
            assertNull(dao.findByCloudId("cloud-netflix-2"))

            // 5. Disconnect acct-1 with purgeItems=true deletes acct-1 items
            val manualItem = DueItemEntity(
                title = "Local Rent",
                amount = 15000.0,
                category = DueCategory.BILL,
                sourceType = SourceType.MANUAL,
                sourceFingerprint = "manual_rent"
            )
            repo.saveManualOrEditedItem(manualItem)

            val disRes = syncRepo.disconnectGmailAccount("acct-1", purgeItems = true)
            assertTrue(disRes is ApiResult.Success)
            assertEquals(1, (disRes as ApiResult.Success).data.dueItemsPurged)
            assertNull(dao.findByCloudId("cloud-hdfc-1"))
            // Local manual item survives!
            assertEquals(1, dao.getAllItemsOnce().size)
            assertEquals("Local Rent", dao.getAllItemsOnce().single().title)
            assertNull(deletedId) // unused in disconnect purge branch
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `triggerGmailSyncAndPull handles ASYNC 202 jobs payload and polls until completion using backend DTO fields`() = runTest {
        val dao = InMemoryDueItemDao()
        val repo = DueItemRepository(dao)
        var statusPollCount = 0

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/gmail/sync") { ex ->
            if (ex.requestURI.path == "/gmail/sync") {
                val body = """
                    {
                      "mode": "ASYNC",
                      "jobs": [
                        {
                          "id": "job-async-1",
                          "gmailAccountId": "acct-async-1",
                          "jobType": "MANUAL",
                          "status": "PENDING",
                          "attemptCount": 1,
                          "messagesScanned": 0,
                          "itemsUpserted": 0,
                          "createdAt": "2026-11-29T10:00:00Z"
                        }
                      ],
                      "results": []
                    }
                """.trimIndent().toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(202, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } else if (ex.requestURI.path == "/gmail/sync/status") {
                statusPollCount++
                val body = """
                    {
                      "accounts": [
                        {
                          "id": "acct-async-1",
                          "gmailEmail": "alice@gmail.com",
                          "status": "ACTIVE",
                          "allInboxScanEnabled": true,
                          "tokenStatus": "ACTIVE",
                          "scope": "https://www.googleapis.com/auth/gmail.readonly",
                          "lastHistoryId": 1025,
                          "lastSyncStatus": "SUCCEEDED",
                          "lastMessagesScanned": 14,
                          "lastItemsUpserted": 2,
                          "createdAt": "2026-11-29T09:00:00Z",
                          "updatedAt": "2026-11-29T10:00:05Z"
                        }
                      ],
                      "recentJobs": [
                        {
                          "id": "job-async-1",
                          "gmailAccountId": "acct-async-1",
                          "jobType": "MANUAL",
                          "status": "SUCCEEDED",
                          "attemptCount": 1,
                          "messagesScanned": 14,
                          "itemsUpserted": 2,
                          "createdAt": "2026-11-29T10:00:00Z",
                          "finishedAt": "2026-11-29T10:00:05Z"
                        }
                      ]
                    }
                """.trimIndent().toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } else {
                ex.sendResponseHeaders(404, 0)
            }
        }
        server.createContext("/due-items") { ex ->
            val body = """
                {
                  "items": [
                    {
                      "id": "cloud-async-item",
                      "gmailAccountId": "acct-async-1",
                      "title": "AWS Billing",
                      "amount": 1200.0,
                      "currencySymbol": "₹",
                      "category": "BILL",
                      "dueDateMs": 1797000000000,
                      "billingCycle": "MONTHLY",
                      "sourceType": "GMAIL",
                      "sourceSender": "billing@aws.amazon.com",
                      "note": "Invoice #AWS-2026",
                      "isPaidOrCompleted": false,
                      "sourceFingerprint": "gmail_aws_2026",
                      "mergedCount": 1,
                      "sourceBadges": ["GMAIL"],
                      "referenceKeys": ["TX:AWS2026"],
                      "createdAt": "2026-11-29T10:00:00Z",
                      "updatedAt": "2026-11-29T10:00:05Z"
                    }
                  ],
                  "count": 1,
                  "serverTime": "2026-11-29T10:00:06Z"
                }
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/"
            val sessionManager = SessionManager(InMemorySessionBackingStore(), AesGcmJvmTokenCipher())
            sessionManager.saveSession(
                UserSession(
                    userId = "user-1",
                    email = "alice@example.com",
                    accessToken = "valid-jwt",
                    refreshToken = "valid-refresh"
                )
            )
            val api = BackendClientFactory.create(
                sessionManager = sessionManager,
                baseUrl = baseUrl,
                allowLoopbackCleartext = true
            )
            val syncRepo = CloudSyncRepository(api, sessionManager, repo, FakeNetworkMonitor(true))
            val report = syncRepo.triggerGmailSyncAndPull(
                waitSync = false,
                maxStatusPolls = 3,
                pollDelayMs = 10L
            )

            assertEquals(1, statusPollCount)
            assertEquals(14, report.messagesScanned)
            assertEquals(2, report.itemsUpserted)
            assertTrue(report.accountErrors.isEmpty())
            assertTrue(report.cloudOutcome is CloudSyncOutcome.Synced)
            assertEquals(1, dao.getAllItemsOnce().size)
            assertEquals("AWS Billing", dao.getAllItemsOnce().single().title)
        } finally {
            server.stop(0)
        }
    }
}

private class InMemoryDueItemDao : DueItemDao {
    private var nextId = 1L
    private val rows = mutableListOf<DueItemEntity>()
    private val flow = MutableStateFlow<List<DueItemEntity>>(emptyList())

    private fun emit() {
        flow.value = rows.filter { !it.isDeletedLocally }.toList()
    }

    override fun observeAllItems(): Flow<List<DueItemEntity>> = flow.map { it }

    override suspend fun getAllItemsOnce(): List<DueItemEntity> =
        rows.filter { !it.isDeletedLocally }.toList()

    override suspend fun getAllItemsIncludingDeletedOnce(): List<DueItemEntity> = rows.toList()

    override suspend fun getScannedItemsOnce(): List<DueItemEntity> =
        rows.filter { !it.isDeletedLocally && it.sourceType != SourceType.MANUAL }.toList()

    override suspend fun findByCloudId(cloudId: String): DueItemEntity? =
        rows.firstOrNull { it.cloudId == cloudId }

    override suspend fun getPendingSyncItems(): List<DueItemEntity> =
        rows.filter { it.syncState == SyncState.PENDING_UPDATE || it.syncState == SyncState.PENDING_DELETE }

    override suspend fun insertAllIgnoreDuplicates(items: List<DueItemEntity>): List<Long> {
        return items.map { item ->
            if (rows.any { it.sourceFingerprint == item.sourceFingerprint }) {
                -1L
            } else {
                val id = if (item.id == 0L) nextId++ else item.id
                rows.add(item.copy(id = id))
                id
            }
        }.also { emit() }
    }

    override suspend fun insertOrReplace(item: DueItemEntity): Long {
        val id = if (item.id == 0L) nextId++ else item.id
        val idx = rows.indexOfFirst { it.id == id || it.sourceFingerprint == item.sourceFingerprint }
        val stored = item.copy(id = id)
        if (idx >= 0) rows[idx] = stored else rows.add(stored)
        emit()
        return id
    }

    override suspend fun updateItem(item: DueItemEntity) {
        val idx = rows.indexOfFirst { it.id == item.id }
        if (idx >= 0) {
            rows[idx] = item
            emit()
        }
    }

    override suspend fun setCompleted(id: Long, completed: Boolean) {
        val idx = rows.indexOfFirst { it.id == id }
        if (idx >= 0) {
            rows[idx] = rows[idx].copy(isPaidOrCompleted = completed)
            emit()
        }
    }

    override suspend fun deleteById(id: Long) {
        rows.removeAll { it.id == id }
        emit()
    }

    override suspend fun deleteByIds(ids: List<Long>) {
        val idSet = ids.toSet()
        rows.removeAll { it.id in idSet }
        emit()
    }

    override suspend fun deleteCloudBackedItems() {
        rows.removeAll { it.cloudId != null }
        emit()
    }

    override suspend fun deleteByGmailAccountId(gmailAccountId: String) {
        rows.removeAll { it.gmailAccountId == gmailAccountId }
        emit()
    }

    override suspend fun clearAll() {
        rows.clear()
        emit()
    }
}

private class JdbcSupportSqliteDatabase(private val conn: Connection) : SupportSQLiteDatabase {
    override fun execSQL(sql: String) {
        conn.createStatement().use { it.execute(sql) }
    }

    override fun execSQL(sql: String, bindArgs: Array<out Any?>) = throw UnsupportedOperationException()
    override fun compileStatement(sql: String): SupportSQLiteStatement = throw UnsupportedOperationException()
    override fun beginTransaction() {}
    override fun beginTransactionNonExclusive() {}
    override fun beginTransactionWithListener(transactionListener: android.database.sqlite.SQLiteTransactionListener) {}
    override fun beginTransactionWithListenerNonExclusive(transactionListener: android.database.sqlite.SQLiteTransactionListener) {}
    override fun endTransaction() {}
    override fun setTransactionSuccessful() {}
    override fun inTransaction(): Boolean = false
    override val isDbLockedByCurrentThread: Boolean = false
    override fun yieldIfContendedSafely(): Boolean = false
    override fun yieldIfContendedSafely(sleepAfterYieldDelayMillis: Long): Boolean = false
    override var version: Int = 2
    override var maximumSize: Long = 0L
    override fun setMaximumSize(numBytes: Long): Long = numBytes
    override var pageSize: Long = 4096L
    override fun query(query: String): Cursor = throw UnsupportedOperationException()
    override fun query(query: String, bindArgs: Array<out Any?>): Cursor = throw UnsupportedOperationException()
    override fun query(query: SupportSQLiteQuery): Cursor = throw UnsupportedOperationException()
    override fun query(query: SupportSQLiteQuery, cancellationSignal: CancellationSignal?): Cursor = throw UnsupportedOperationException()
    override fun insert(table: String, conflictAlgorithm: Int, values: ContentValues): Long = throw UnsupportedOperationException()
    override fun delete(table: String, whereClause: String?, whereArgs: Array<out Any?>?): Int = throw UnsupportedOperationException()
    override fun update(table: String, conflictAlgorithm: Int, values: ContentValues, whereClause: String?, whereArgs: Array<out Any?>?): Int = throw UnsupportedOperationException()
    override val isReadOnly: Boolean = false
    override val isOpen: Boolean = true
    override fun needUpgrade(newVersion: Int): Boolean = false
    override val path: String = ":memory:"
    override fun setLocale(locale: Locale) {}
    override fun setMaxSqlCacheSize(cacheSize: Int) {}
    override fun setForeignKeyConstraintsEnabled(enabled: Boolean) {}
    override fun enableWriteAheadLogging(): Boolean = false
    override fun disableWriteAheadLogging() {}
    override val isWriteAheadLoggingEnabled: Boolean = false
    override val attachedDbs: List<android.util.Pair<String, String>>? = null
    override val isDatabaseIntegrityOk: Boolean = true
    override fun close() = conn.close()
}
