package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface CapturedNotificationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(notification: CapturedNotificationEntity)

    @Query("SELECT * FROM captured_notifications WHERE processed = 0 ORDER BY postedAtMillis DESC LIMIT 300")
    suspend fun getUnprocessed(): List<CapturedNotificationEntity>

    @Query("SELECT * FROM captured_notifications ORDER BY postedAtMillis DESC LIMIT 300")
    suspend fun getRecentAll(): List<CapturedNotificationEntity>

    @Query("UPDATE captured_notifications SET processed = 1 WHERE id IN (:ids)")
    suspend fun markProcessed(ids: List<Long>)

    @Query("DELETE FROM captured_notifications WHERE postedAtMillis < :olderThanMillis")
    suspend fun pruneOlderThan(olderThanMillis: Long)
}
