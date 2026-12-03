package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LicenseDao {
    @Query("SELECT * FROM license_keys ORDER BY createdAtMs DESC")
    fun observeAllKeys(): Flow<List<LicenseKeyEntity>>

    @Query("SELECT * FROM license_keys WHERE keyCode = :keyCode LIMIT 1")
    suspend fun getKey(keyCode: String): LicenseKeyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertKey(entity: LicenseKeyEntity)

    @Query("DELETE FROM license_keys WHERE keyCode = :keyCode")
    suspend fun deleteKey(keyCode: String)
}
