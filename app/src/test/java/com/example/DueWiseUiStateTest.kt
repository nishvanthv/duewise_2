package com.example

import com.example.data.local.DueItemEntity
import com.example.data.model.DueCategory
import com.example.ui.DueWiseUiState
import com.example.ui.FormatUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DueWiseUiStateTest {

    private val dayMs = 24L * 60L * 60L * 1000L

    private fun item(
        id: Long,
        title: String,
        amount: Double,
        dueDateMillis: Long?,
        isPaid: Boolean = false
    ): DueItemEntity {
        return DueItemEntity(
            id = id,
            title = title,
            amount = amount,
            category = DueCategory.BILL,
            dueDateMillis = dueDateMillis,
            isPaidOrCompleted = isPaid,
            sourceFingerprint = "fp_$id"
        )
    }

    @Test
    fun `partitions upcoming today future and nodate separately from past dates`() {
        val todayNoon = FormatUtils.noonDaysFromNow(0)
        val todayStart = FormatUtils.startOfDay(todayNoon)
        val yesterdayNoon = todayNoon - dayMs
        val fiveDaysAgoNoon = todayNoon - 5 * dayMs
        val tomorrowNoon = todayNoon + dayMs

        val uiState = DueWiseUiState(
            selectedTab = DueCategory.BILL,
            allItems = listOf(
                item(1L, "Old Utility", 500.0, fiveDaysAgoNoon),
                item(2L, "Yesterday Card", 1200.0, yesterdayNoon),
                item(3L, "Today Fiber", 799.0, todayNoon),
                item(4L, "Tomorrow Water", 300.0, tomorrowNoon),
                item(5L, "Undated Gas", 450.0, null)
            )
        )

        val upcoming = uiState.upcomingItemsForTab(DueCategory.BILL, todayStart)
        val past = uiState.pastDateItemsForTab(DueCategory.BILL, todayStart)

        assertEquals(listOf("Today Fiber", "Tomorrow Water", "Undated Gas"), upcoming.map { it.title })
        assertEquals(listOf("Yesterday Card", "Old Utility"), past.map { it.title })
        assertEquals(3, uiState.upcomingActiveCountForTab(DueCategory.BILL, todayStart))
        assertEquals(2, uiState.pastDateActiveCountForTab(DueCategory.BILL, todayStart))
        assertEquals(1549.0, uiState.totalDueForSelectedTab(todayStart), 0.01)
        assertEquals("Today Fiber", uiState.nextDueItemForSelectedTab(todayStart)?.title)
    }

    @Test
    fun `past items exclude upcoming next due and hero total when only past dates exist`() {
        val todayNoon = FormatUtils.noonDaysFromNow(0)
        val todayStart = FormatUtils.startOfDay(todayNoon)
        val twoDaysAgo = todayNoon - 2 * dayMs

        val uiState = DueWiseUiState(
            selectedTab = DueCategory.BILL,
            allItems = listOf(
                item(1L, "Missed Bill", 999.0, twoDaysAgo)
            )
        )

        assertEquals(0, uiState.upcomingItemsForTab(DueCategory.BILL, todayStart).size)
        assertEquals(1, uiState.pastDateItemsForTab(DueCategory.BILL, todayStart).size)
        assertEquals(0.0, uiState.totalDueForSelectedTab(todayStart), 0.01)
        assertNull(uiState.nextDueItemForSelectedTab(todayStart))
    }
}
