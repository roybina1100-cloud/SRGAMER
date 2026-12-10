package com.example.data.remote

import android.content.Context
import com.example.R
import com.example.data.local.LicenseKeySummary
import com.example.data.local.SandboxConfig
import com.example.engine.WorkspaceProvisioner.Companion.CloudVaultUpdate
import com.example.security.VaultCipher
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

/**
 * Encrypted Firebase Firestore synchronization repository for license keys and sandbox configuration.
 * All cloud operations require Firebase initialization and an authenticated Google Sign-In session.
 */
class FirestoreRepository(
    private val db: FirebaseFirestore?,
    private val auth: FirebaseAuth? = runCatching { FirebaseAuth.getInstance() }.getOrNull()
) {

    constructor(context: Context) : this(
        db = runCatching {
            val appCtx = context.applicationContext
            if (FirebaseApp.getApps(appCtx).isNotEmpty()) {
                FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
            } else {
                null
            }
        }.getOrNull(),
        auth = runCatching {
            if (FirebaseApp.getApps(context.applicationContext).isNotEmpty()) {
                FirebaseAuth.getInstance()
            } else {
                null
            }
        }.getOrNull()
    )

    private fun currentUserIdOrNull(): String? {
        if (db == null || auth == null) return null
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
    }

    private fun requireUserId(): String =
        currentUserIdOrNull()
            ?: throw IllegalStateException("Google Sign-In required before accessing Firebase Firestore.")

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeLicenses(): Flow<List<LicenseKeySummary>> {
        val activeDb = db ?: return flowOf(emptyList())
        val activeAuth = auth ?: return flowOf(emptyList())
        return callbackFlow {
            val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
                trySend(firebaseAuth.currentUser)
            }
            activeAuth.addAuthStateListener(listener)
            trySend(activeAuth.currentUser)
            awaitClose { activeAuth.removeAuthStateListener(listener) }
        }.flatMapLatest { user ->
            if (user == null || user.uid.isBlank()) {
                flowOf(emptyList())
            } else {
                val uid = user.uid
                val isBootstrappedAdmin = user.email == ADMIN_BOOTSTRAP_EMAIL && user.isEmailVerified
                val query = if (isBootstrappedAdmin) {
                    activeDb.collection("licenses")
                } else {
                    activeDb.collection("licenses").whereEqualTo("ownerId", uid)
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
                        if (exceptionToLog != null && activeAuth.currentUser?.uid == uid) {
                            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                        }
                        throw firestoreError ?: error
                    }
            }
        }
    }

    suspend fun getLicenseByCode(keyCode: String): Result<LicenseKeySummary?> {
        if (currentUserIdOrNull() == null) {
            return Result.failure(IllegalStateException("Cloud sync not signed in"))
        }
        val path = "licenses/$keyCode"
        return try {
            requireUserId()
            require(keyCode.isNotBlank()) { "License key code cannot be blank" }
            val doc = db!!.collection("licenses").document(keyCode).get().await()
            val record = doc.toObject(
                FirestoreLicenseRecord::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
            Result.success(record?.toSummary())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun createLicense(
        keyCode: String,
        maxDevices: Int,
        durationMinutes: Long,
        note: String,
        createdAtMsOverride: Long = System.currentTimeMillis(),
        firstActivatedAtMs: Long? = null,
        expiresAtMs: Long? = null,
        boundDevices: List<String> = emptyList(),
        isRevoked: Boolean = false,
        allowUserReset: Boolean = true,
        resetCount: Int = 0
    ): Result<LicenseKeySummary> {
        val safeDevices = maxDevices.coerceIn(1, 1000)
        val safeMinutes = durationMinutes.coerceIn(1L, 5256000L)
        val safeNote = note.trim().take(120)
        val localSummary = LicenseKeySummary(
            keyCode = keyCode,
            maxDevices = safeDevices,
            durationMinutes = safeMinutes,
            createdAtMs = createdAtMsOverride,
            firstActivatedAtMs = firstActivatedAtMs,
            expiresAtMs = expiresAtMs,
            boundDevices = boundDevices.distinct(),
            isRevoked = isRevoked,
            note = safeNote,
            allowUserReset = allowUserReset,
            resetCount = resetCount
        )

        val uid = currentUserIdOrNull()
            ?: return Result.failure(IllegalStateException("Cloud sync not signed in"))
        val path = "licenses/$keyCode"
        return try {
            val encryptedNote = if (safeNote.isBlank()) "" else VaultCipher.encryptText(safeNote)
            require(encryptedNote.length <= 512) { "Encrypted note exceeds schema limit" }
            val payload = mapOf(
                "ownerId" to uid,
                "maxDevices" to safeDevices,
                "durationMinutes" to safeMinutes,
                "firstActivatedAtMs" to (firstActivatedAtMs ?: 0L),
                "expiresAtMs" to (expiresAtMs ?: 0L),
                "boundDevices" to boundDevices.distinct().take(1000),
                "revoked" to isRevoked,
                "note" to encryptedNote,
                "allowUserReset" to allowUserReset,
                "resetCount" to resetCount,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db!!.collection("licenses").document(keyCode).set(payload).await()
            Result.success(localSummary)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun bindDeviceToLicense(
        keyCode: String,
        boundDevices: List<String>,
        firstActivatedAtMs: Long,
        expiresAtMs: Long
    ): Result<Unit> {
        if (currentUserIdOrNull() == null) {
            return Result.failure(IllegalStateException("Cloud sync not signed in"))
        }
        val path = "licenses/$keyCode"
        return try {
            requireUserId()
            db!!.collection("licenses").document(keyCode).update(
                mapOf(
                    "boundDevices" to boundDevices.distinct().take(1000),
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
            Result.failure(e)
        }
    }

    suspend fun resetLicense(keyCode: String, resetCount: Int = 0): Result<Unit> {
        if (currentUserIdOrNull() == null) {
            return Result.failure(IllegalStateException("Cloud sync not signed in"))
        }
        val path = "licenses/$keyCode"
        return try {
            requireUserId()
            db!!.collection("licenses").document(keyCode).update(
                mapOf(
                    "boundDevices" to emptyList<String>(),
                    "firstActivatedAtMs" to 0L,
                    "expiresAtMs" to 0L,
                    "revoked" to false,
                    "resetCount" to resetCount,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun toggleRevokeLicense(keyCode: String, revoked: Boolean): Result<Unit> {
        if (currentUserIdOrNull() == null) {
            return Result.failure(IllegalStateException("Cloud sync not signed in"))
        }
        val path = "licenses/$keyCode"
        return try {
            requireUserId()
            db!!.collection("licenses").document(keyCode).update(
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
            Result.failure(e)
        }
    }

    suspend fun deleteLicense(keyCode: String): Result<Unit> {
        if (currentUserIdOrNull() == null) {
            return Result.failure(IllegalStateException("Cloud sync not signed in"))
        }
        val path = "licenses/$keyCode"
        return try {
            requireUserId()
            db!!.collection("licenses").document(keyCode).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun saveUserConfig(config: SandboxConfig): Result<Unit> {
        val resolvedUid = currentUserIdOrNull()
            ?: return Result.failure(IllegalStateException("Cloud sync not signed in"))
        val path = "users/$resolvedUid"
        return try {
            val docRef = db!!.collection("users").document(resolvedUid)
            val existing = docRef.get().await()
            val validRegion = if (config.region.uppercase() == "BD") "BD" else "IND"
            val validProxyMode = when (config.proxyMode.uppercase()) {
                "CUSTOM", "DIRECT" -> config.proxyMode.uppercase()
                else -> "AUTO"
            }
            val cleanGuild = config.guildId.trim().ifBlank { "3057112074" }.take(120)
            val encryptedGuild = VaultCipher.encryptText(cleanGuild)
            val cleanProxy = config.customProxy.trim().take(200)
            val encryptedProxy = if (cleanProxy.isBlank()) "" else VaultCipher.encryptText(cleanProxy)
            val cleanTg = config.telegramChannelUrl.trim().take(200)
            val encryptedTg = if (cleanTg.isBlank()) "" else VaultCipher.encryptText(cleanTg)
            val cleanMaintMsg = config.maintenanceMessage.trim().ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE }.take(240)
            val encryptedMaintMsg = VaultCipher.encryptText(cleanMaintMsg)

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
            Result.failure(e)
        }
    }

    suspend fun fetchUserConfig(): Result<SandboxConfig?> {
        val resolvedUid = currentUserIdOrNull()
            ?: return Result.failure(IllegalStateException("Cloud sync not signed in"))
        val path = "users/$resolvedUid"
        return try {
            val doc = db!!.collection("users").document(resolvedUid).get().await()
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
            Result.failure(e)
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
        note = VaultCipher.decryptText(note),
        allowUserReset = allowUserReset,
        resetCount = resetCount.toInt().coerceAtLeast(0)
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeVaultModules(): Flow<List<CloudVaultUpdate>> {
        val activeDb = db ?: return flowOf(emptyList())
        val activeAuth = auth ?: return flowOf(emptyList())
        return callbackFlow {
            val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
                trySend(firebaseAuth.currentUser)
            }
            activeAuth.addAuthStateListener(listener)
            trySend(activeAuth.currentUser)
            awaitClose { activeAuth.removeAuthStateListener(listener) }
        }.flatMapLatest { user ->
            if (user == null || user.uid.isBlank()) {
                flowOf(emptyList())
            } else {
                val uid = user.uid
                val isBootstrappedAdmin = user.email == ADMIN_BOOTSTRAP_EMAIL && user.isEmailVerified
                val query = if (isBootstrappedAdmin) {
                    activeDb.collection("vault_modules")
                } else {
                    activeDb.collection("vault_modules").whereEqualTo("ownerId", uid)
                }
                val path = "vault_modules"
                query.snapshots()
                    .map { snapshot ->
                        snapshot.documents.mapNotNull { doc ->
                            val rec = doc.toObject(
                                FirestoreVaultModule::class.java,
                                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                            ) ?: return@mapNotNull null
                            val decName = VaultCipher.decryptText(rec.encryptedName)
                            if (decName.isBlank()) return@mapNotNull null
                            val decPayload = if (rec.deleted || rec.encryptedPayload.isEmpty()) {
                                null
                            } else {
                                VaultCipher.decryptText(rec.encryptedPayload)
                            }
                            CloudVaultUpdate(
                                fileName = decName,
                                plainContent = decPayload,
                                deleted = rec.deleted
                            )
                        }
                    }
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        val exceptionToLog = firestoreError ?: (error as? Exception)
                        if (exceptionToLog != null && activeAuth.currentUser?.uid == uid) {
                            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                        }
                        throw firestoreError ?: error
                    }
            }
        }
    }

    suspend fun upsertVaultModule(fileName: String, plainContent: String): Result<Unit> {
        val uid = currentUserIdOrNull()
            ?: return Result.failure(IllegalStateException("Cloud sync not signed in"))
        val slotId = VaultCipher.vaultSlotName(fileName).removeSuffix(".dat")
        val path = "vault_modules/$slotId"
        return try {
            val encryptedName = VaultCipher.encryptText(fileName)
            val encryptedPayload = if (plainContent.isEmpty()) "" else VaultCipher.encryptText(plainContent)
            require(encryptedPayload.length <= 900_000) {
                "Encrypted module exceeds 900 KB cloud sync limit (saved locally in encrypted vault)"
            }
            val docRef = db!!.collection("vault_modules").document(slotId)
            val existing = docRef.get().await()
            if (existing.exists()) {
                docRef.update(
                    mapOf(
                        "ownerId" to (existing.getString("ownerId") ?: uid),
                        "encryptedName" to encryptedName,
                        "encryptedPayload" to encryptedPayload,
                        "sizeBytes" to plainContent.length,
                        "deleted" to false,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "ownerId" to uid,
                        "encryptedName" to encryptedName,
                        "encryptedPayload" to encryptedPayload,
                        "sizeBytes" to plainContent.length,
                        "deleted" to false,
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
            Result.failure(e)
        }
    }

    suspend fun markVaultModuleDeleted(fileName: String): Result<Unit> {
        val uid = currentUserIdOrNull()
            ?: return Result.failure(IllegalStateException("Cloud sync not signed in"))
        val slotId = VaultCipher.vaultSlotName(fileName).removeSuffix(".dat")
        val path = "vault_modules/$slotId"
        return try {
            val encryptedName = VaultCipher.encryptText(fileName)
            val docRef = db!!.collection("vault_modules").document(slotId)
            val existing = docRef.get().await()
            if (existing.exists()) {
                docRef.update(
                    mapOf(
                        "ownerId" to (existing.getString("ownerId") ?: uid),
                        "encryptedName" to encryptedName,
                        "encryptedPayload" to "",
                        "sizeBytes" to 0,
                        "deleted" to true,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "ownerId" to uid,
                        "encryptedName" to encryptedName,
                        "encryptedPayload" to "",
                        "sizeBytes" to 0,
                        "deleted" to true,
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
            Result.failure(e)
        }
    }

    companion object {
        private const val ADMIN_BOOTSTRAP_EMAIL = "roybina1100@gmail.com"
    }
}
