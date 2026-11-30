package com.example

import com.example.data.local.AesGcmJvmTokenCipher
import com.example.data.local.DueItemDao
import com.example.data.local.DueItemEntity
import com.example.data.local.DueItemRepository
import com.example.data.local.InMemorySessionBackingStore
import com.example.data.local.NotificationPrefsState
import com.example.data.local.SessionManager
import com.example.data.local.SyncState
import com.example.data.local.UserSession
import com.example.data.model.SourceType
import com.example.data.remote.BackendClientFactory
import com.example.data.remote.FakeNetworkMonitor
import com.example.data.sync.CloudSyncRepository
import com.example.notifications.NotificationHelper
import com.example.notifications.PushEventType
import com.example.scanner.GmailOAuthCallbackResult
import com.example.scanner.GmailOAuthCoordinator
import com.example.scanner.LocalNotificationSource
import com.example.scanner.LocalSmsSource
import com.example.scanner.NotificationScanOutput
import com.example.scanner.OnDeviceTransactionParser
import com.example.scanner.ScanCoordinator
import com.example.scanner.SmsScanOutput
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

class ScanCoordinatorAndOAuthNotificationsTest {

    @Test
    fun `GmailOAuthCoordinator parses connected and failure callback URIs accurately`() {
        val connected = GmailOAuthCoordinator.parseCallbackUri(
            scheme = "duewise",
            host = "oauth",
            path = "/callback",
            status = "connected",
            accountId = "acct-123",
            email = "alice@gmail.com",
            reason = null
        )
        assertTrue(connected is GmailOAuthCallbackResult.Connected)
        assertEquals("acct-123", (connected as GmailOAuthCallbackResult.Connected).accountId)
        assertEquals("alice@gmail.com", connected.email)

        val denied = GmailOAuthCoordinator.parseCallbackUri(
            scheme = "duewise",
            host = "oauth",
            path = "/callback",
            status = "error",
            accountId = null,
            email = null,
            reason = "access_denied"
        )
        assertTrue(denied is GmailOAuthCallbackResult.Failed)
        assertTrue((denied as GmailOAuthCallbackResult.Failed).reason.contains("cancelled", ignoreCase = true))

        assertNull(
            GmailOAuthCoordinator.parseCallbackUri(
                scheme = "https",
                host = "example.com",
                path = "/callback",
                status = "connected",
                accountId = null,
                email = null,
                reason = null
            )
        )
    }

    @Test
    fun `NotificationHelper parses FCM payloads and enforces user notification preferences without PII`() {
        val payload = NotificationHelper.parsePayload(
            mapOf(
                "eventType" to "NEW_BILLS_DETECTED",
                "accountId" to "acct-1",
                "itemsUpserted" to "3",
                "messagesScanned" to "12"
            )
        )
        assertNotNull(payload)
        assertEquals(PushEventType.NEW_BILLS_DETECTED, payload!!.eventType)
        assertEquals(3, payload.itemsUpserted)

        assertTrue(NotificationHelper.shouldDisplay(payload, NotificationPrefsState(notifyNewBills = true)))
        assertFalse(NotificationHelper.shouldDisplay(payload, NotificationPrefsState(notifyNewBills = false)))

        val display = NotificationHelper.buildDisplayContent(payload)
        assertEquals(NotificationHelper.CHANNEL_NEW_BILLS, display.channelId)
        assertTrue(display.title.contains("3"))

        val syncPayload = NotificationHelper.parsePayload(
            mapOf("eventType" to "SYNC_COMPLETED", "messagesScanned" to "5")
        )!!
        assertFalse(NotificationHelper.shouldDisplay(syncPayload, NotificationPrefsState(notifySyncUpdates = false)))
        assertTrue(NotificationHelper.shouldDisplay(syncPayload, NotificationPrefsState(notifySyncUpdates = true)))
    }

    @Test
    fun `ScanCoordinator combines local SMS and Notification scanning with cloud Gmail sync and preserves paste and share`() = runTest {
        val dao = SimpleMemoryDao()
        val repo = DueItemRepository(dao)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/gmail/sync") { ex ->
            val body = """
                {
                  "mode": "SYNC",
                  "results": [
                    {
                      "jobId": "job-1",
                      "accountId": "acct-1",
                      "gmailEmail": "alice@gmail.com",
                      "status": "SUCCEEDED",
                      "messagesListed": 5,
                      "newMessagesInspected": 5,
                      "itemsUpserted": 1
                    }
                  ]
                }
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/gmail/sync/status") { ex ->
            val body = """{"accounts":[],"recentJobs":[]}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/due-items") { ex ->
            val body = """
                {
                  "items": [
                    {
                      "id": "cloud-bill-1",
                      "gmailAccountId": "acct-1",
                      "title": "Airtel Fiber",
                      "amount": 999.0,
                      "currencySymbol": "₹",
                      "category": "BILL",
                      "dueDateMs": 1796904000000,
                      "billingCycle": "MONTHLY",
                      "sourceType": "GMAIL",
                      "sourceSender": "billing@airtel.in",
                      "note": "Invoice #AIR-88",
                      "isPaidOrCompleted": false,
                      "sourceFingerprint": "gmail_airtel_88",
                      "mergedCount": 1,
                      "sourceBadges": ["GMAIL"],
                      "referenceKeys": ["TX:AIR88"],
                      "createdAt": "2026-11-29T10:00:00Z",
                      "updatedAt": "2026-11-29T10:00:00Z"
                    }
                  ],
                  "count": 1,
                  "serverTime": "2026-11-29T10:01:00Z"
                }
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val sessionManager = SessionManager(InMemorySessionBackingStore(), AesGcmJvmTokenCipher())
            sessionManager.saveSession(
                UserSession(
                    userId = "u-1",
                    email = "alice@example.com",
                    accessToken = "jwt-123"
                )
            )
            val api = BackendClientFactory.create(
                sessionManager = sessionManager,
                baseUrl = "http://127.0.0.1:${server.address.port}/",
                allowLoopbackCleartext = true
            )
            val cloudSync = CloudSyncRepository(api, sessionManager, repo, FakeNetworkMonitor(true))

            val smsSource = object : LocalSmsSource {
                override fun hasPermission(): Boolean = true
                override suspend fun scanInbox(defaultCurrency: String): SmsScanOutput {
                    val candidate = OnDeviceTransactionParser.parse(
                        rawText = "Out for delivery: Your Amazon order #404-1234567 is arriving today. Please keep ₹1,299.00 ready for Cash on Delivery (COD).",
                        sender = "VM-AMAZON",
                        sourceType = SourceType.SMS,
                        referenceTimeMillis = 1_796_000_000_000L
                    )!!
                    return SmsScanOutput(messagesInspected = 4, candidates = listOf(candidate))
                }
            }
            val notifSource = object : LocalNotificationSource {
                override fun isEnabled(): Boolean = true
                override suspend fun scanNotifications(defaultCurrency: String): NotificationScanOutput {
                    return NotificationScanOutput(notificationsInspected = 2, candidates = emptyList())
                }
            }

            val coordinator = ScanCoordinator(smsSource, notifSource, repo, cloudSync)
            val report = coordinator.scanAllAuthorized(
                syncCloudGmail = true,
                connectedGmailCount = 1,
                defaultCurrency = "₹"
            )

            assertEquals(11, report.messagesScanned) // 4 SMS + 2 Notif + 5 Cloud Gmail
            assertEquals(2, report.newItemsAdded)
            assertTrue(report.sourcesScanned.contains("SMS"))
            assertTrue(report.sourcesScanned.contains("Notifications"))
            assertTrue(report.sourcesScanned.any { it.contains("Gmail Cloud") })
            assertEquals(2, dao.getAllItemsOnce().size)

            // Paste & Share continue working locally
            val pasted = coordinator.scanPastedText(
                rawText = "Your Spotify Duo plan will auto-renew on 18 Dec 2026 for ₹149.00.",
                senderOrSource = "Manual Paste",
                defaultCurrency = "₹"
            )
            assertEquals(1, pasted)

            val shared = coordinator.scanSharedText(
                rawText = "BESCOM Electricity Bill due 22 Dec 2026 amount ₹1,850.00.",
                senderOrSource = "BESCOM",
                defaultCurrency = "₹"
            )
            assertEquals(1, shared.insertedCount)
            assertEquals(4, dao.getAllItemsOnce().size)
        } finally {
            server.stop(0)
        }
    }
}

private class SimpleMemoryDao : DueItemDao {
    private var nextId = 1L
    private val rows = mutableListOf<DueItemEntity>()
    private val flow = MutableStateFlow<List<DueItemEntity>>(emptyList())

    override fun observeAllItems(): Flow<List<DueItemEntity>> = flow.map { it }
    override suspend fun getAllItemsOnce(): List<DueItemEntity> = rows.filter { !it.isDeletedLocally }.toList()
    override suspend fun getAllItemsIncludingDeletedOnce(): List<DueItemEntity> = rows.toList()
    override suspend fun getScannedItemsOnce(): List<DueItemEntity> =
        rows.filter { !it.isDeletedLocally && it.sourceType != SourceType.MANUAL }.toList()
    override suspend fun findByCloudId(cloudId: String): DueItemEntity? = rows.firstOrNull { it.cloudId == cloudId }
    override suspend fun getPendingSyncItems(): List<DueItemEntity> =
        rows.filter { it.syncState == SyncState.PENDING_UPDATE || it.syncState == SyncState.PENDING_DELETE }
    override suspend fun insertAllIgnoreDuplicates(items: List<DueItemEntity>): List<Long> =
        items.map { item ->
            if (rows.any { it.sourceFingerprint == item.sourceFingerprint }) -1L
            else {
                val id = if (item.id == 0L) nextId++ else item.id
                rows.add(item.copy(id = id))
                id
            }
        }.also { flow.value = rows.toList() }
    override suspend fun insertOrReplace(item: DueItemEntity): Long {
        val id = if (item.id == 0L) nextId++ else item.id
        val idx = rows.indexOfFirst { it.id == id || it.sourceFingerprint == item.sourceFingerprint }
        if (idx >= 0) rows[idx] = item.copy(id = id) else rows.add(item.copy(id = id))
        flow.value = rows.toList()
        return id
    }
    override suspend fun updateItem(item: DueItemEntity) {
        val idx = rows.indexOfFirst { it.id == item.id }
        if (idx >= 0) rows[idx] = item
        flow.value = rows.toList()
    }
    override suspend fun setCompleted(id: Long, completed: Boolean) {}
    override suspend fun deleteById(id: Long) { rows.removeAll { it.id == id }; flow.value = rows.toList() }
    override suspend fun deleteByIds(ids: List<Long>) { rows.removeAll { it.id in ids.toSet() }; flow.value = rows.toList() }
    override suspend fun deleteCloudBackedItems() { rows.removeAll { it.cloudId != null }; flow.value = rows.toList() }
    override suspend fun deleteByGmailAccountId(gmailAccountId: String) { rows.removeAll { it.gmailAccountId == gmailAccountId }; flow.value = rows.toList() }
    override suspend fun clearAll() { rows.clear(); flow.value = emptyList() }
}
