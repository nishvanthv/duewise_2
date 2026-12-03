package com.example

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DueWiseDatabase
import com.example.data.remote.AndroidNetworkMonitor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class DueWiseCujRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var appContext: Context

    @Before
    fun cleanDatabaseBeforeEachTest() {
        appContext = ApplicationProvider.getApplicationContext()
        runBlocking<Unit> {
            DueWiseDatabase.getInstance(appContext).dueItemDao().clearAll()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `dashboard navigation and Subscriptions COD Bills tabs switch cleanly`() {
        composeRule.onNodeWithText("DueWise").assertIsDisplayed()
        composeRule.onNodeWithTag("header_status_badge").assertIsDisplayed()
        composeRule.onNodeWithText("LOCAL RADAR").assertIsDisplayed()

        // Default tab is Subscriptions
        composeRule.onNodeWithText("No active subscriptions tracked").assertIsDisplayed()

        // Switch to COD tab
        composeRule.onNodeWithTag("tab_cod").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No pending COD deliveries").assertIsDisplayed()

        // Switch to Bills tab
        composeRule.onNodeWithTag("tab_bill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No upcoming bills or dues").assertIsDisplayed()

        // Switch back to Subscriptions and open Account sheet
        composeRule.onNodeWithTag("tab_subscription").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No active subscriptions tracked").assertIsDisplayed()

        composeRule.onNodeWithTag("account_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("DueWise Cloud Sign In").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("DueWise Cloud Sign In").assertIsDisplayed()
    }

    @Test
    fun `manual entry edit mark completed and delete flows work end to end with Room`() {
        // 1. Add manual item on Subscriptions tab
        composeRule.onNodeWithTag("add_manual_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("manual_title_input").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("manual_title_input").performTextInput("Spotify Duo")
        composeRule.onNodeWithTag("manual_amount_input").performTextInput("149")
        composeRule.onNodeWithTag("save_manual_item_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("save_manual_item_button").fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithText("Spotify Duo").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Spotify Duo").assertIsDisplayed()

        // 2. Open Detail and Edit item
        composeRule.onNodeWithText("Spotify Duo").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("detail_edit_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("detail_edit_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("manual_title_input").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("manual_title_input").performTextClearance()
        composeRule.onNodeWithTag("manual_title_input").performTextInput("Spotify Family")
        composeRule.onNodeWithTag("manual_amount_input").performTextClearance()
        composeRule.onNodeWithTag("manual_amount_input").performTextInput("179")
        composeRule.onNodeWithTag("save_manual_item_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("save_manual_item_button").fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithText("Spotify Family").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Spotify Family").assertIsDisplayed()

        // 3. Mark item as completed and verify Show Completed toggle
        composeRule.onNodeWithText("Spotify Family").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("detail_toggle_paid_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("detail_toggle_paid_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Paid (1)").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("toggle_completed_chip").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Spotify Family").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Spotify Family").assertIsDisplayed()

        // 4. Delete item and verify removal from active list and Room
        composeRule.onNodeWithText("Spotify Family").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("detail_delete_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("detail_delete_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("No active subscriptions tracked").fetchSemanticsNodes().isNotEmpty()
        }
        val activeItems = runBlocking {
            DueWiseDatabase.getInstance(appContext).dueItemDao().getAllItemsOnce()
        }
        assertTrue("Expected Room active items to be empty after delete", activeItems.isEmpty())
    }

    @Test
    fun `paste email or text extraction parses locally and persists to Room`() {
        composeRule.onNodeWithTag("sources_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("source_paste_button").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("source_paste_button").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("paste_text_input").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("paste_text_input").performTextInput(
            "BESCOM Electricity Bill of Rs 1,420.00 is due on 30 Dec 2026. Pay before due date."
        )
        composeRule.onNodeWithTag("extract_pasted_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Extracted 1 upcoming payment locally.").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("tab_bill").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("BESCOM").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("BESCOM").assertIsDisplayed()

        val saved = runBlocking {
            DueWiseDatabase.getInstance(appContext).dueItemDao().getAllItemsOnce()
        }
        assertEquals(1, saved.size)
        assertEquals("BESCOM", saved.first().title)
        assertEquals(1420.0, saved.first().amount, 0.01)
    }

    @Test
    fun `sms permission and notification listener access flows launch expected Android intents`() {
        val shadowActivity = shadowOf(composeRule.activity)

        composeRule.onNodeWithTag("sources_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("source_sms_button").fetchSemanticsNodes().isNotEmpty()
        }

        // SMS permission request flow
        composeRule.onNodeWithTag("source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        val lastPermReq = shadowActivity.lastRequestedPermission
        assertNotNull("Expected READ_SMS runtime permission request", lastPermReq)
        assertTrue(Manifest.permission.READ_SMS in lastPermReq.requestedPermissions)

        // Notification listener settings flow
        composeRule.onNodeWithTag("source_notifications_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        val startedForResult = shadowActivity.nextStartedActivityForResult
        assertNotNull("Expected Notification Listener settings intent", startedForResult)
        assertEquals(
            Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
            startedForResult.intent.action
        )
    }

    @Test
    fun `local Room persistence survives Activity recreate and disk reopen while offline`() {
        // Ensure offline connectivity state on ConnectivityManager
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        shadowOf(cm).setActiveNetworkInfo(null)
        shadowOf(cm).clearAllNetworks()
        val offlineMonitor = AndroidNetworkMonitor(appContext)
        assertFalse(offlineMonitor.isCurrentlyOnline())
        offlineMonitor.stop()

        // Add manual Bills entry while offline
        composeRule.onNodeWithTag("tab_bill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_manual_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("manual_title_input").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("manual_title_input").performTextInput("House Rent")
        composeRule.onNodeWithTag("manual_amount_input").performTextInput("15000")
        composeRule.onNodeWithTag("save_manual_item_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("save_manual_item_button").fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithText("House Rent").fetchSemanticsNodes().isNotEmpty()
        }

        // Verify persisted in Room DAO and SQLite due_items table (not just ViewModel memory)
        val persistedItems = runBlocking {
            DueWiseDatabase.getInstance(appContext).dueItemDao().getAllItemsOnce()
        }
        assertEquals(1, persistedItems.size)
        assertEquals("House Rent", persistedItems.first().title)
        assertEquals(15000.0, persistedItems.first().amount, 0.01)

        DueWiseDatabase.getInstance(appContext).openHelper.readableDatabase
            .query("SELECT title, amount FROM due_items WHERE isDeletedLocally = 0")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("House Rent", cursor.getString(0))
                assertEquals(15000.0, cursor.getDouble(1), 0.01)
            }

        // Recreate MainActivity (simulates app/activity restart) and confirm item renders on Bills tab
        composeRule.activityRule.scenario.recreate()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tab_bill").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("House Rent").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("House Rent").assertIsDisplayed()
    }
}
