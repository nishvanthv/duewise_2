package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.data.model.SourceType

@Entity(
    tableName = "due_items",
    indices = [
        Index(value = ["sourceFingerprint"], unique = true),
        Index(value = ["category", "isPaidOrCompleted"])
    ]
)
data class DueItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val amount: Double,
    val currencySymbol: String = "₹",
    val category: DueCategory,
    val dueDateMillis: Long? = null,
    val billingCycle: BillingCycle = BillingCycle.ONE_TIME,
    val sourceType: SourceType = SourceType.MANUAL,
    val sourceSender: String = "",
    val rawSnippet: String = "",
    val note: String = "",
    val isPaidOrCompleted: Boolean = false,
    val sourceFingerprint: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val referenceKeys: String = "",
    val mergedCount: Int = 1,
    val sourceBadges: String = "",
    val seenMessageKeys: String = ""
)
