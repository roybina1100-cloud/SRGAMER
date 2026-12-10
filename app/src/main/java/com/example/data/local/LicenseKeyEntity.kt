package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "license_keys")
data class LicenseKeyEntity(
    @PrimaryKey val keyCode: String,
    val maxDevices: Int,
    val durationMinutes: Long,
    val createdAtMs: Long,
    val firstActivatedAtMs: Long? = null,
    val expiresAtMs: Long? = null,
    val boundDeviceIdsJson: String = "[]",
    val isRevoked: Boolean = false,
    val note: String = "",
    val allowUserReset: Boolean = true,
    val resetCount: Int = 0
)
