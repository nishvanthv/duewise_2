package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.BillingCycle
import com.example.data.model.DueCategory
import com.example.data.model.SourceType

class DueWiseTypeConverters {
    @TypeConverter
    fun fromCategory(value: DueCategory): String = value.name

    @TypeConverter
    fun toCategory(value: String): DueCategory =
        runCatching { DueCategory.valueOf(value) }.getOrDefault(DueCategory.BILL)

    @TypeConverter
    fun fromBillingCycle(value: BillingCycle): String = value.name

    @TypeConverter
    fun toBillingCycle(value: String): BillingCycle =
        runCatching { BillingCycle.valueOf(value) }.getOrDefault(BillingCycle.ONE_TIME)

    @TypeConverter
    fun fromSourceType(value: SourceType): String = value.name

    @TypeConverter
    fun toSourceType(value: String): SourceType =
        runCatching { SourceType.valueOf(value) }.getOrDefault(SourceType.MANUAL)
}

@Database(
    entities = [DueItemEntity::class, CapturedNotificationEntity::class],
    version = 2,
    exportSchema = false
)
@TypeConverters(DueWiseTypeConverters::class)
abstract class DueWiseDatabase : RoomDatabase() {
    abstract fun dueItemDao(): DueItemDao
    abstract fun capturedNotificationDao(): CapturedNotificationDao

    companion object {
        @Volatile
        private var INSTANCE: DueWiseDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE due_items ADD COLUMN referenceKeys TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE due_items ADD COLUMN mergedCount INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE due_items ADD COLUMN sourceBadges TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE due_items ADD COLUMN seenMessageKeys TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): DueWiseDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    DueWiseDatabase::class.java,
                    "duewise_local.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
