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

    @TypeConverter
    fun fromSyncState(value: SyncState): String = value.name

    @TypeConverter
    fun toSyncState(value: String): SyncState =
        runCatching { SyncState.valueOf(value) }.getOrDefault(SyncState.LOCAL_ONLY)
}

@Database(
    entities = [DueItemEntity::class, CapturedNotificationEntity::class],
    version = 3,
    exportSchema = false
)
@TypeConverters(DueWiseTypeConverters::class)
abstract class DueWiseDatabase : RoomDatabase() {
    abstract fun dueItemDao(): DueItemDao
    abstract fun capturedNotificationDao(): CapturedNotificationDao

    companion object {
        @Volatile
        private var INSTANCE: DueWiseDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE due_items ADD COLUMN referenceKeys TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE due_items ADD COLUMN mergedCount INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE due_items ADD COLUMN sourceBadges TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE due_items ADD COLUMN seenMessageKeys TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE due_items ADD COLUMN cloudId TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE due_items ADD COLUMN gmailAccountId TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE due_items ADD COLUMN cloudUpdatedAtMillis INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE due_items ADD COLUMN lastSyncedAtMillis INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE due_items ADD COLUMN syncState TEXT NOT NULL DEFAULT 'LOCAL_ONLY'")
                db.execSQL("ALTER TABLE due_items ADD COLUMN isDeletedLocally INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE due_items ADD COLUMN conflictNote TEXT DEFAULT NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_due_items_cloudId` ON `due_items` (`cloudId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_due_items_syncState` ON `due_items` (`syncState`)")
            }
        }

        fun getInstance(context: Context): DueWiseDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    DueWiseDatabase::class.java,
                    "duewise_local.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
