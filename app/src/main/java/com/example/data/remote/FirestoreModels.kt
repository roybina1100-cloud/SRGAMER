package com.example.data.remote

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class FirestoreUserConfig(
    @DocumentId val id: String = "",
    val userId: String = "",
    val region: String = "IND",
    val botCount: Long = 8L,
    val guildId: String = "3057112074",
    val proxyMode: String = "AUTO",
    val customProxy: String = "",
    val autoFallback: Boolean = true,
    val maintenanceEnabled: Boolean = false,
    val telegramChannelUrl: String = "",
    val maintenanceMessage: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FirestoreLicenseRecord(
    @DocumentId val id: String = "",
    val ownerId: String = "",
    val maxDevices: Long = 1L,
    val durationMinutes: Long = 60L,
    val firstActivatedAtMs: Long = 0L,
    val expiresAtMs: Long = 0L,
    val boundDevices: List<String> = emptyList(),
    val revoked: Boolean = false,
    val note: String = "",
    val allowUserReset: Boolean = true,
    val resetCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FirestoreVaultModule(
    @DocumentId val id: String = "",
    val ownerId: String = "",
    val encryptedName: String = "",
    val encryptedPayload: String = "",
    val sizeBytes: Long = 0L,
    val deleted: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)
