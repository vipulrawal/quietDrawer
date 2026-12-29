package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [NotificationEntity::class, AppFilterEntity::class, TokenLearningEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class QuietDrawerDatabase : RoomDatabase() {
    abstract fun notificationDao(): NotificationDao
    abstract fun appFilterDao(): AppFilterDao
    abstract fun tokenLearningDao(): TokenLearningDao

    companion object {
        @Volatile
        private var INSTANCE: QuietDrawerDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE filtered_notifications ADD COLUMN deepLinkUrl TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE filtered_notifications ADD COLUMN personUri TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `app_token_learning` (
                        `packageName` TEXT NOT NULL,
                        `token` TEXT NOT NULL,
                        `openCount` INTEGER NOT NULL,
                        `singleArchiveCount` INTEGER NOT NULL,
                        `batchArchiveCount` INTEGER NOT NULL,
                        `lastSeenAt` INTEGER NOT NULL,
                        PRIMARY KEY(`packageName`, `token`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_app_token_learning_packageName_lastSeenAt` ON `app_token_learning` (`packageName`, `lastSeenAt`)"
                )
            }
        }

        fun getInstance(context: Context): QuietDrawerDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    QuietDrawerDatabase::class.java,
                    "quietdrawer.db",
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
