package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [LicenseKeyEntity::class], version = 1, exportSchema = false)
abstract class SrDatabase : RoomDatabase() {
    abstract fun licenseDao(): LicenseDao

    companion object {
        @Volatile
        private var INSTANCE: SrDatabase? = null

        fun getInstance(context: Context): SrDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    SrDatabase::class.java,
                    "sr_termhost_db"
                ).build()
                INSTANCE = instance
                instance
            }
        }
    }
}
