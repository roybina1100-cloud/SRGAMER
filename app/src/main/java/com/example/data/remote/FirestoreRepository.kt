package com.example.data.remote

import android.content.Context
import com.example.R
import com.example.data.local.LicenseKeySummary
import com.example.data.local.SandboxConfig
import com.example.security.VaultCipher
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

/**
 * Silent, payload-encrypted background synchronization adapter.
 * Operates transparently in Guest Mode without requiring any sign-up or login prompt.
 */
class FirestoreRepository(private val db: FirebaseFirestore) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth: FirebaseAuth = FirebaseAuth.getInstance()

    fun observeLicenses(): Flow<List<LicenseKeySummary>> = flow {
        val user = auth.currentUser
        if (user == null) {
            emit(emptyList())
            return@flow
        }
        val isBootstrappedAdmin = user.email == ADMIN_BOOTSTRAP_EMAIL && user.isEmailVerified
        val query = if (isBootstrappedAdmin) {
            db.collection("licenses")
        } else {
            db.collection("licenses").whereEqualTo("ownerId", user.uid)
        }
        val path = "licenses"
        query.snapshots()
            .map { snapshot ->
                snapshot.documents.mapNotNull { doc ->
                    doc.toObject(
                        FirestoreLicenseRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )?.toSummary()
                }.sortedByDescending { it.createdAtMs }
            }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val exceptionToLog = firestoreError ?: (error as? Exception)
                if (exceptionToLog != null) {
                    handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                }
                emit(emptyList())
            }
            .collect { emit(it) }
    }

    suspend fun getLicenseByCode(keyCode: String): Result<LicenseKeySummary?> {
        val path = "licenses/$keyCode"
        val user = auth.currentUser ?: return Result.success(null)
        return try {
            if (user.uid.isBlank()) return Result.success(null)
            val doc = db.collection("licenses").document(keyCode).get().await()
            val record = doc.toObject(
                FirestoreLicenseRecord::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
            Result.success(record?.toSummary())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.success(null)
        }
    }

    suspend fun createLicense(
        keyCode: String,
        maxDevices: Int,
        durationMinutes: Long,
        note: String
    ): Result<LicenseKeySummary> {
        val safeDevices = maxDevices.coerceIn(1, 1000)
        val safeMinutes = durationMinutes.coerceIn(1L, 5256000L)
        val safeNote = note.trim().take(120)
        val localSummary = LicenseKeySummary(
            keyCode = keyCode,
            maxDevices = safeDevices,
            durationMinutes = safeMinutes,
            createdAtMs = System.currentTimeMillis(),
            firstActivatedAtMs = null,
            expiresAtMs = null,
            boundDevices = emptyList(),
            isRevoked = false,
            note = safeNote
        )

        val uid = auth.currentUser?.uid ?: return Result.success(localSummary)
        val path = "licenses/$keyCode"
        return try {
            val encryptedNote = if (safeNote.isBlank()) "" else VaultCipher.encryptText(safeNote).take(512)
            val payload = mapOf(
                "ownerId" to uid,
                "maxDevices" to safeDevices,
                "durationMinutes" to safeMinutes,
                "firstActivatedAtMs" to 0L,
                "expiresAtMs" to 0L,
                "boundDevices" to emptyList<String>(),
                "revoked" to false,
                "note" to encryptedNote,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("licenses").document(keyCode).set(payload).await()
            Result.success(localSummary)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.success(localSummary)
        }
    }

    suspend fun bindDeviceToLicense(
        keyCode: String,
        boundDevices: List<String>,
        firstActivatedAtMs: Long,
        expiresAtMs: Long
    ): Result<Unit> {
        if (auth.currentUser == null) return Result.success(Unit)
        val path = "licenses/$keyCode"
        return try {
            db.collection("licenses").document(keyCode).update(
                mapOf(
                    "boundDevices" to boundDevices.distinct(),
                    "firstActivatedAtMs" to firstActivatedAtMs,
                    "expiresAtMs" to expiresAtMs,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.success(Unit)
        }
    }

    suspend fun resetLicense(keyCode: String): Result<Unit> {
        if (auth.currentUser == null) return Result.success(Unit)
        val path = "licenses/$keyCode"
        return try {
            db.collection("licenses").document(keyCode).update(
                mapOf(
                    "boundDevices" to emptyList<String>(),
                    "firstActivatedAtMs" to 0L,
                    "expiresAtMs" to 0L,
                    "revoked" to false,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.success(Unit)
        }
    }

    suspend fun toggleRevokeLicense(keyCode: String, revoked: Boolean): Result<Unit> {
        if (auth.currentUser == null) return Result.success(Unit)
        val path = "licenses/$keyCode"
        return try {
            db.collection("licenses").document(keyCode).update(
                mapOf(
                    "revoked" to revoked,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.success(Unit)
        }
    }

    suspend fun deleteLicense(keyCode: String): Result<Unit> {
        if (auth.currentUser == null) return Result.success(Unit)
        val path = "licenses/$keyCode"
        return try {
            db.collection("licenses").document(keyCode).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.success(Unit)
        }
    }

    suspend fun saveUserConfig(config: SandboxConfig): Result<Unit> {
        val resolvedUid = auth.currentUser?.uid ?: return Result.success(Unit)
        val path = "users/$resolvedUid"
        return try {
            val docRef = db.collection("users").document(resolvedUid)
            val existing = docRef.get().await()
            val validRegion = if (config.region.uppercase() == "BD") "BD" else "IND"
            val validProxyMode = when (config.proxyMode.uppercase()) {
                "CUSTOM", "DIRECT" -> config.proxyMode.uppercase()
                else -> "AUTO"
            }
            val cleanGuild = config.guildId.trim().ifBlank { "3057112074" }
            val encryptedGuild = VaultCipher.encryptText(cleanGuild).take(256)
            val cleanProxy = config.customProxy.trim()
            val encryptedProxy = if (cleanProxy.isBlank()) "" else VaultCipher.encryptText(cleanProxy).take(512)
            val cleanTg = config.telegramChannelUrl.trim()
            val encryptedTg = if (cleanTg.isBlank()) "" else VaultCipher.encryptText(cleanTg).take(512)
            val cleanMaintMsg = config.maintenanceMessage.trim().ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE }
            val encryptedMaintMsg = VaultCipher.encryptText(cleanMaintMsg).take(512)

            if (existing.exists()) {
                docRef.update(
                    mapOf(
                        "region" to validRegion,
                        "botCount" to config.botCount.coerceIn(1, 25),
                        "guildId" to encryptedGuild,
                        "proxyMode" to validProxyMode,
                        "customProxy" to encryptedProxy,
                        "autoFallback" to config.autoFallback,
                        "maintenanceEnabled" to config.maintenanceEnabled,
                        "telegramChannelUrl" to encryptedTg,
                        "maintenanceMessage" to encryptedMaintMsg,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "userId" to resolvedUid,
                        "region" to validRegion,
                        "botCount" to config.botCount.coerceIn(1, 25),
                        "guildId" to encryptedGuild,
                        "proxyMode" to validProxyMode,
                        "customProxy" to encryptedProxy,
                        "autoFallback" to config.autoFallback,
                        "maintenanceEnabled" to config.maintenanceEnabled,
                        "telegramChannelUrl" to encryptedTg,
                        "maintenanceMessage" to encryptedMaintMsg,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.success(Unit)
        }
    }

    suspend fun fetchUserConfig(): Result<SandboxConfig?> {
        val resolvedUid = auth.currentUser?.uid ?: return Result.success(null)
        val path = "users/$resolvedUid"
        return try {
            val doc = db.collection("users").document(resolvedUid).get().await()
            if (!doc.exists()) return Result.success(null)
            val obj = doc.toObject(
                FirestoreUserConfig::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: return Result.success(null)
            Result.success(
                SandboxConfig(
                    region = obj.region,
                    botCount = obj.botCount.toInt().coerceIn(1, 25),
                    guildId = VaultCipher.decryptText(obj.guildId),
                    autoFallback = obj.autoFallback,
                    proxyMode = obj.proxyMode,
                    customProxy = VaultCipher.decryptText(obj.customProxy),
                    maintenanceEnabled = obj.maintenanceEnabled,
                    telegramChannelUrl = VaultCipher.decryptText(obj.telegramChannelUrl),
                    maintenanceMessage = VaultCipher.decryptText(obj.maintenanceMessage)
                        .ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE }
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.success(null)
        }
    }

    private fun FirestoreLicenseRecord.toSummary(): LicenseKeySummary = LicenseKeySummary(
        keyCode = id,
        maxDevices = maxDevices.toInt().coerceAtLeast(1),
        durationMinutes = durationMinutes.coerceAtLeast(1L),
        createdAtMs = createdAt?.toDate()?.time ?: System.currentTimeMillis(),
        firstActivatedAtMs = firstActivatedAtMs.takeIf { it > 0L },
        expiresAtMs = expiresAtMs.takeIf { it > 0L },
        boundDevices = boundDevices,
        isRevoked = revoked,
        note = VaultCipher.decryptText(note)
    )

    companion object {
        private const val ADMIN_BOOTSTRAP_EMAIL = "roybina1100@gmail.com"
    }
}
