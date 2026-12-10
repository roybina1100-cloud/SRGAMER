package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [LicenseKeyEntity::class], version = 2, exportSchema = false)
abstract class SrDatabase : RoomDatabase() {
    abstract fun licenseDao(): LicenseDao

    companion object {
        @Volatile
        private var INSTANCE: SrDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE license_keys ADD COLUMN allowUserReset INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE license_keys ADD COLUMN resetCount INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun getInstance(context: Context): SrDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    SrDatabase::class.java,
                    "sr_termhost_db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(dropAllTables = false)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
