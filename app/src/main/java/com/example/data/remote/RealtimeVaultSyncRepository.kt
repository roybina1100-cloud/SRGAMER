package com.example.data.remote

import android.content.Context
import android.util.Log
import com.example.data.local.LicenseKeySummary
import com.example.engine.WorkspaceProvisioner.Companion.CloudVaultUpdate
import com.example.security.VaultCipher
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.TypeAdapter
import com.google.gson.TypeAdapterFactory
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.tasks.await

/**
 * Cross-device encrypted synchronization via Firebase Realtime Database
 * (`https://admin-panel-d48f2-default-rtdb.firebaseio.com`) serialized with Gson.
 * Sensitive payloads, module filenames/contents, bot tokens, and policy blobs
 * are encrypted with AES-256-GCM via [VaultCipher].
 */
class RealtimeVaultSyncRepository(
    private val rtdb: FirebaseDatabase?,
    private val gson: Gson = createConfiguredGson()
) {
    constructor(context: Context) : this(
        rtdb = FirebaseManager.realtimeDatabase(context)
    )

    private val stringListType = TypeToken.getParameterized(List::class.java, String::class.java).type
    private val mapType = TypeToken.getParameterized(Map::class.java, String::class.java, Any::class.java).type

    fun isConnected(): Boolean = rtdb != null

    fun observeLicenses(): Flow<List<LicenseKeySummary>> {
        val db = rtdb ?: return flowOf(emptyList())
        val ref = db.getReference(NODE_LICENSES)
        return callbackFlow {
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val items = snapshot.children.mapNotNull { child ->
                        parseLicenseSnapshot(child)
                    }.sortedByDescending { it.createdAtMs }
                    trySend(items)
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.w(TAG, "RTDB licenses listener cancelled: ${error.message}")
                    trySend(emptyList())
                }
            }
            ref.addValueEventListener(listener)
            awaitClose { ref.removeEventListener(listener) }
        }
    }

    suspend fun getLicenseByCode(keyCode: String): Result<LicenseKeySummary?> {
        val db = rtdb ?: return Result.failure(IllegalStateException("Realtime Database not initialized"))
        val safeCode = keyCode.trim().uppercase()
        if (safeCode.isBlank()) return Result.success(null)
        return try {
            val snap = db.getReference(NODE_LICENSES).child(safeCode).get().await()
            Result.success(parseLicenseSnapshot(snap))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "RTDB getLicenseByCode failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun upsertLicense(summary: LicenseKeySummary): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("Realtime Database not initialized"))
        return try {
            val dto = RtdbEncryptedLicense(
                keyCode = summary.keyCode,
                maxDevices = summary.maxDevices,
                durationMinutes = summary.durationMinutes,
                createdAtMs = summary.createdAtMs,
                firstActivatedAtMs = summary.firstActivatedAtMs ?: 0L,
                expiresAtMs = summary.expiresAtMs ?: 0L,
                boundDevicesEnc = VaultCipher.encryptText(gson.toJson(summary.boundDevices.distinct(), stringListType)),
                revoked = summary.isRevoked,
                noteEnc = if (summary.note.isBlank()) "" else VaultCipher.encryptText(summary.note),
                allowUserReset = summary.allowUserReset,
                resetCount = summary.resetCount,
                updatedAtMs = System.currentTimeMillis()
            )
            val map: Map<String, Any> = gson.fromJson(gson.toJson(dto), mapType)
            db.getReference(NODE_LICENSES).child(summary.keyCode).setValue(map).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "RTDB upsertLicense failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun deleteLicense(keyCode: String): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("Realtime Database not initialized"))
        val safeCode = keyCode.trim().uppercase()
        return try {
            db.getReference(NODE_LICENSES).child(safeCode).removeValue().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "RTDB deleteLicense failed: ${e.message}")
            Result.failure(e)
        }
    }

    fun observeVaultModules(): Flow<List<CloudVaultUpdate>> {
        val db = rtdb ?: return flowOf(emptyList())
        val ref = db.getReference(NODE_VAULT_MODULES)
        return callbackFlow {
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val updates = snapshot.children.mapNotNull { child ->
                        parseVaultModuleSnapshot(child)
                    }
                    trySend(updates)
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.w(TAG, "RTDB vault_modules listener cancelled: ${error.message}")
                    trySend(emptyList())
                }
            }
            ref.addValueEventListener(listener)
            awaitClose { ref.removeEventListener(listener) }
        }
    }

    suspend fun upsertVaultModule(fileName: String, plainContent: String): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("Realtime Database not initialized"))
        val slotId = VaultCipher.vaultSlotName(fileName).removeSuffix(".dat")
        return try {
            val dto = RtdbEncryptedVaultModule(
                slotId = slotId,
                encryptedName = VaultCipher.encryptText(fileName),
                encryptedPayload = if (plainContent.isEmpty()) "" else VaultCipher.encryptText(plainContent),
                sizeBytes = plainContent.length,
                deleted = false,
                updatedAtMs = System.currentTimeMillis()
            )
            val map: Map<String, Any> = gson.fromJson(gson.toJson(dto), mapType)
            db.getReference(NODE_VAULT_MODULES).child(slotId).setValue(map).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "RTDB upsertVaultModule failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun markVaultModuleDeleted(fileName: String): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("Realtime Database not initialized"))
        val slotId = VaultCipher.vaultSlotName(fileName).removeSuffix(".dat")
        return try {
            val dto = RtdbEncryptedVaultModule(
                slotId = slotId,
                encryptedName = VaultCipher.encryptText(fileName),
                encryptedPayload = "",
                sizeBytes = 0,
                deleted = true,
                updatedAtMs = System.currentTimeMillis()
            )
            val map: Map<String, Any> = gson.fromJson(gson.toJson(dto), mapType)
            db.getReference(NODE_VAULT_MODULES).child(slotId).setValue(map).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "RTDB markVaultModuleDeleted failed: ${e.message}")
            Result.failure(e)
        }
    }

    fun observeAdminPolicy(): Flow<AdminControlPolicy?> {
        val db = rtdb ?: return flowOf(null)
        val ref = db.getReference(NODE_ADMIN_POLICY)
        return callbackFlow {
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val policy = parsePolicySnapshot(snapshot)
                    if (policy != null) trySend(policy)
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.w(TAG, "RTDB policy listener cancelled: ${error.message}")
                }
            }
            ref.addValueEventListener(listener)
            awaitClose { ref.removeEventListener(listener) }
        }
    }

    suspend fun saveAdminPolicy(policy: AdminControlPolicy): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("Realtime Database not initialized"))
        return try {
            val payload = policy.copy(updatedAtMs = System.currentTimeMillis())
            val encryptedBlob = VaultCipher.encryptText(gson.toJson(payload))
            db.getReference(NODE_ADMIN_POLICY).setValue(
                mapOf(
                    "cipherBlob" to encryptedBlob,
                    "updatedAtMs" to payload.updatedAtMs
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "RTDB saveAdminPolicy failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun fetchAdminPolicy(): AdminControlPolicy? {
        val db = rtdb ?: return null
        return runCatching {
            val snap = db.getReference(NODE_ADMIN_POLICY).get().await()
            parsePolicySnapshot(snap)
        }.getOrNull()
    }

    fun observeDevicePresence(): Flow<List<DevicePresenceInfo>> {
        val db = rtdb ?: return flowOf(emptyList())
        val ref = db.getReference(NODE_DEVICES)
        return callbackFlow {
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val list = snapshot.children.mapNotNull { child ->
                        runCatching {
                            gson.fromJson(gson.toJson(child.value), DevicePresenceInfo::class.java)
                        }.getOrNull()?.takeIf { it.shieldId.isNotBlank() }
                    }.sortedByDescending { it.lastSeenMs }
                    trySend(list)
                }

                override fun onCancelled(error: DatabaseError) {
                    trySend(emptyList())
                }
            }
            ref.addValueEventListener(listener)
            awaitClose { ref.removeEventListener(listener) }
        }
    }

    suspend fun reportDevicePresence(info: DevicePresenceInfo): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("RTDB unavailable"))
        val safeId = info.shieldId.trim().uppercase()
        if (safeId.isBlank()) return Result.success(Unit)
        return try {
            val map: Map<String, Any> = gson.fromJson(gson.toJson(info), mapType)
            db.getReference(NODE_DEVICES).child(safeId).setValue(map).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun observeBlockedDevices(): Flow<List<BlockedDeviceRecord>> {
        val db = rtdb ?: return flowOf(emptyList())
        val ref = db.getReference(NODE_BLOCKED_DEVICES)
        return callbackFlow {
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val list = snapshot.children.mapNotNull { child ->
                        runCatching {
                            gson.fromJson(gson.toJson(child.value), BlockedDeviceRecord::class.java)
                        }.getOrNull()?.takeIf { it.shieldId.isNotBlank() }
                    }.sortedByDescending { it.blockedAtMs }
                    trySend(list)
                }

                override fun onCancelled(error: DatabaseError) {
                    trySend(emptyList())
                }
            }
            ref.addValueEventListener(listener)
            awaitClose { ref.removeEventListener(listener) }
        }
    }

    suspend fun setDeviceBlocked(shieldId: String, blocked: Boolean, reason: String = "Blocked by Admin"): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("RTDB unavailable"))
        val safeId = shieldId.trim().uppercase()
        if (safeId.isBlank()) return Result.success(Unit)
        return try {
            val ref = db.getReference(NODE_BLOCKED_DEVICES).child(safeId)
            if (blocked) {
                val rec = BlockedDeviceRecord(shieldId = safeId, reason = reason, blockedAtMs = System.currentTimeMillis())
                val map: Map<String, Any> = gson.fromJson(gson.toJson(rec), mapType)
                ref.setValue(map).await()
            } else {
                ref.removeValue().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun observeTamperAlerts(): Flow<List<TamperAlertRecord>> {
        val db = rtdb ?: return flowOf(emptyList())
        val ref = db.getReference(NODE_TAMPER_ALERTS)
        return callbackFlow {
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val list = snapshot.children.mapNotNull { child ->
                        runCatching {
                            gson.fromJson(gson.toJson(child.value), TamperAlertRecord::class.java)
                        }.getOrNull()?.takeIf { it.id.isNotBlank() }
                    }.sortedByDescending { it.timestampMs }
                    trySend(list)
                }

                override fun onCancelled(error: DatabaseError) {
                    trySend(emptyList())
                }
            }
            ref.addValueEventListener(listener)
            awaitClose { ref.removeEventListener(listener) }
        }
    }

    suspend fun logTamperAlert(shieldId: String, reason: String): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("RTDB unavailable"))
        return try {
            val id = "alert_${System.currentTimeMillis()}_${shieldId.takeLast(5)}"
            val rec = TamperAlertRecord(
                id = id,
                shieldId = shieldId,
                reason = reason,
                timestampMs = System.currentTimeMillis(),
                read = false
            )
            val map: Map<String, Any> = gson.fromJson(gson.toJson(rec), mapType)
            db.getReference(NODE_TAMPER_ALERTS).child(id).setValue(map).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun markAllTamperAlertsRead(alerts: List<TamperAlertRecord>): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("RTDB unavailable"))
        return try {
            alerts.filter { !it.read }.forEach { alert ->
                db.getReference(NODE_TAMPER_ALERTS).child(alert.id).child("read").setValue(true).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun clearTamperAlerts(): Result<Unit> {
        val db = rtdb ?: return Result.failure(IllegalStateException("RTDB unavailable"))
        return try {
            db.getReference(NODE_TAMPER_ALERTS).removeValue().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun tryAcquireOrRenewBotLease(myShieldId: String, model: String, ttlMs: Long = 25_000L): BotFailoverLease {
        val now = System.currentTimeMillis()
        val fallback = BotFailoverLease(myShieldId, model, now + ttlMs, now)
        val db = rtdb ?: return fallback
        return runCatching {
            val snap = db.getReference(NODE_BOT_LEASE).get().await()
            val current = if (snap.exists()) {
                runCatching { gson.fromJson(gson.toJson(snap.value), BotFailoverLease::class.java) }.getOrNull()
            } else {
                null
            }
            val shouldClaim = current == null ||
                current.leaderShieldId.isBlank() ||
                current.leaderShieldId == myShieldId ||
                current.expiresAtMs < now
            if (shouldClaim) {
                val claimed = BotFailoverLease(
                    leaderShieldId = myShieldId,
                    leaderModel = model,
                    expiresAtMs = now + ttlMs,
                    updatedAtMs = now
                )
                val map: Map<String, Any> = gson.fromJson(gson.toJson(claimed), mapType)
                db.getReference(NODE_BOT_LEASE).setValue(map).await()
                claimed
            } else {
                current!!
            }
        }.getOrDefault(fallback)
    }

    suspend fun releaseBotLease(myShieldId: String) {
        val db = rtdb ?: return
        runCatching {
            val snap = db.getReference(NODE_BOT_LEASE).get().await()
            val current = runCatching { gson.fromJson(gson.toJson(snap.value), BotFailoverLease::class.java) }.getOrNull()
            if (current?.leaderShieldId == myShieldId) {
                db.getReference(NODE_BOT_LEASE).removeValue().await()
            }
        }
    }

    private fun parsePolicySnapshot(snapshot: DataSnapshot): AdminControlPolicy? {
        if (!snapshot.exists()) return null
        return runCatching {
            val cipherBlob = snapshot.child("cipherBlob").getValue(String::class.java)
            if (!cipherBlob.isNullOrBlank()) {
                val json = VaultCipher.decryptText(cipherBlob)
                gson.fromJson(json, AdminControlPolicy::class.java)
            } else {
                gson.fromJson(gson.toJson(snapshot.value), AdminControlPolicy::class.java)
            }
        }.getOrNull()
    }

    private fun parseLicenseSnapshot(snapshot: DataSnapshot): LicenseKeySummary? {
        if (!snapshot.exists()) return null
        return runCatching {
            val dto = gson.fromJson(gson.toJson(snapshot.value), RtdbEncryptedLicense::class.java)
                ?: return null
            if (dto.keyCode.isBlank()) return null
            val decryptedDevicesJson = if (dto.boundDevicesEnc.isBlank()) {
                "[]"
            } else {
                VaultCipher.decryptText(dto.boundDevicesEnc)
            }
            val devices: List<String> = runCatching {
                gson.fromJson<List<String>>(decryptedDevicesJson, stringListType)
            }.getOrDefault(emptyList())
            val note = if (dto.noteEnc.isBlank()) "" else VaultCipher.decryptText(dto.noteEnc)
            LicenseKeySummary(
                keyCode = dto.keyCode,
                maxDevices = dto.maxDevices.coerceAtLeast(1),
                durationMinutes = dto.durationMinutes.coerceAtLeast(1L),
                createdAtMs = dto.createdAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                firstActivatedAtMs = dto.firstActivatedAtMs.takeIf { it > 0L },
                expiresAtMs = dto.expiresAtMs.takeIf { it > 0L },
                boundDevices = devices,
                isRevoked = dto.revoked,
                note = note,
                allowUserReset = dto.allowUserReset,
                resetCount = dto.resetCount
            )
        }.getOrNull()
    }

    private fun parseVaultModuleSnapshot(snapshot: DataSnapshot): CloudVaultUpdate? {
        if (!snapshot.exists()) return null
        return runCatching {
            val dto = gson.fromJson(gson.toJson(snapshot.value), RtdbEncryptedVaultModule::class.java)
                ?: return null
            val name = VaultCipher.decryptText(dto.encryptedName)
            if (name.isBlank()) return null
            val content = if (dto.deleted || dto.encryptedPayload.isEmpty()) {
                null
            } else {
                VaultCipher.decryptText(dto.encryptedPayload)
            }
            CloudVaultUpdate(
                fileName = name,
                plainContent = content,
                deleted = dto.deleted
            )
        }.getOrNull()
    }

    companion object {
        private const val TAG = "RtdbVaultSync"
        private const val NODE_LICENSES = "sr_vault/licenses"
        private const val NODE_VAULT_MODULES = "sr_vault/vault_modules"
        private const val NODE_ADMIN_POLICY = "sr_vault/policy"
        private const val NODE_DEVICES = "sr_vault/devices"
        private const val NODE_BLOCKED_DEVICES = "sr_vault/blocked_devices"
        private const val NODE_TAMPER_ALERTS = "sr_vault/tamper_alerts"
        private const val NODE_BOT_LEASE = "sr_vault/bot_lease"

        /**
         * Hardened Gson instance following Google Gson Troubleshooting.md:
         * - Avoids serializeNulls() so null properties are not written into Firebase RTDB/DataStore.
         * - Registers [KotlinNullSafeTypeAdapterFactory] so explicit JSON null fields fall back to
         *   Kotlin default property values instead of injecting null into non-nullable Kotlin vals.
         */
        fun createConfiguredGson(): Gson = GsonBuilder()
            .registerTypeAdapterFactory(KotlinNullSafeTypeAdapterFactory())
            .create()
    }
}

/**
 * Strips explicit JsonNull entries inside JSON objects for DTO classes in [com.example.data.remote]
 * so Kotlin non-nullable `val` properties preserve their constructor default values.
 */
private class KotlinNullSafeTypeAdapterFactory : TypeAdapterFactory {
    override fun <T : Any> create(gson: Gson, type: TypeToken<T>): TypeAdapter<T>? {
        val raw = type.rawType
        if (!raw.name.startsWith("com.example.data.remote.")) return null
        val delegate = gson.getDelegateAdapter(this, type)
        val elementAdapter = gson.getAdapter(JsonElement::class.java)

        return object : TypeAdapter<T>() {
            override fun write(out: JsonWriter, value: T?) {
                delegate.write(out, value)
            }

            override fun read(reader: JsonReader): T? {
                if (reader.peek() == JsonToken.NULL) {
                    reader.nextNull()
                    return null
                }
                val tree = elementAdapter.read(reader)
                val sanitized = stripNullObjectEntries(tree)
                return delegate.fromJsonTree(sanitized)
            }
        }
    }

    private fun stripNullObjectEntries(elem: JsonElement): JsonElement {
        if (elem.isJsonObject) {
            val copy = JsonObject()
            elem.asJsonObject.entrySet().forEach { (k, v) ->
                if (!v.isJsonNull) {
                    copy.add(k, stripNullObjectEntries(v))
                }
            }
            return copy
        }
        return elem
    }
}
