package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DueItemDao {
    @Query(
        """
        SELECT * FROM due_items
        WHERE isDeletedLocally = 0
        ORDER BY isPaidOrCompleted ASC,
                 CASE WHEN dueDateMillis IS NULL THEN 1 ELSE 0 END ASC,
                 dueDateMillis ASC,
                 createdAtMillis DESC
        """
    )
    fun observeAllItems(): Flow<List<DueItemEntity>>

    @Query("SELECT * FROM due_items WHERE isDeletedLocally = 0")
    suspend fun getAllItemsOnce(): List<DueItemEntity>

    @Query("SELECT * FROM due_items")
    suspend fun getAllItemsIncludingDeletedOnce(): List<DueItemEntity>

    @Query("SELECT * FROM due_items WHERE isDeletedLocally = 0 AND sourceType != 'MANUAL'")
    suspend fun getScannedItemsOnce(): List<DueItemEntity>

    @Query("SELECT * FROM due_items WHERE cloudId = :cloudId LIMIT 1")
    suspend fun findByCloudId(cloudId: String): DueItemEntity?

    @Query("SELECT * FROM due_items WHERE syncState IN ('PENDING_UPDATE', 'PENDING_DELETE')")
    suspend fun getPendingSyncItems(): List<DueItemEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnoreDuplicates(items: List<DueItemEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(item: DueItemEntity): Long

    @Update
    suspend fun updateItem(item: DueItemEntity)

    @Query("UPDATE due_items SET isPaidOrCompleted = :completed WHERE id = :id")
    suspend fun setCompleted(id: Long, completed: Boolean)

    @Query("DELETE FROM due_items WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM due_items WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM due_items WHERE cloudId IS NOT NULL")
    suspend fun deleteCloudBackedItems()

    @Query("DELETE FROM due_items WHERE gmailAccountId = :gmailAccountId")
    suspend fun deleteByGmailAccountId(gmailAccountId: String)

    @Query("DELETE FROM due_items")
    suspend fun clearAll()
}
