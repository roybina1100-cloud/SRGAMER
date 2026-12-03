package com.example.data.local

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import com.example.data.remote.FirestoreRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

data class LicenseKeySummary(
    val keyCode: String,
    val maxDevices: Int,
    val durationMinutes: Long,
    val createdAtMs: Long,
    val firstActivatedAtMs: Long?,
    val expiresAtMs: Long?,
    val boundDevices: List<String>,
    val isRevoked: Boolean,
    val note: String
) {
    fun isExpired(nowMs: Long): Boolean = expiresAtMs != null && nowMs >= expiresAtMs

    fun remainingMs(nowMs: Long): Long {
        val exp = expiresAtMs ?: return durationMinutes * 60_000L
        return (exp - nowMs).coerceAtLeast(0L)
    }
}

data class LicenseCreateOutcome(
    val key: LicenseKeySummary,
    val syncedToCloud: Boolean,
    val cloudError: String? = null
)

sealed interface LicenseValidationResult {
    data class Valid(val key: LicenseKeySummary) : LicenseValidationResult
    data class Invalid(val reason: String) : LicenseValidationResult
}

class LicenseManager(
    private val context: Context,
    private val dao: LicenseDao,
    private val prefs: AppPreferences,
    private val firestoreRepo: FirestoreRepository
) {
    private val secureRandom = SecureRandom()

    val localKeysFlow: Flow<List<LicenseKeySummary>> = dao.observeAllKeys().map { list ->
        list.map { it.toSummary() }
    }

    fun observeCloudLicenses(): Flow<List<LicenseKeySummary>> =
        firestoreRepo.observeLicenses()

    @SuppressLint("HardwareIds")
    suspend fun getCurrentDeviceId(): String {
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()
        return if (!androidId.isNullOrBlank() && androidId != "9774d56d682e549c") {
            "android-$androidId"
        } else {
            prefs.getOrCreateFallbackDeviceId()
        }
    }

    /**
     * Validates hidden administrator access via salted SHA-256 constant-time hash comparison;
     * zero plaintext credentials or reversible key bytes exist in APK bytecode or logs.
     */
    fun isValidAdminAuthorization(input: String): Boolean {
        val candidate = input.trim().uppercase()
        if (candidate.isEmpty()) return false
        val actualDigest = MessageDigest.getInstance("SHA-256")
            .digest(("$ADMIN_SALT::$candidate").toByteArray(StandardCharsets.UTF_8))
        val expectedDigest = hexToBytes(ADMIN_SHA256_HEX)
        return MessageDigest.isEqual(actualDigest, expectedDigest)
    }

    suspend fun createLicenseKey(
        maxDevices: Int,
        durationMinutes: Long,
        note: String = ""
    ): Result<LicenseCreateOutcome> {
        val safeDevices = maxDevices.coerceIn(1, 1000)
        val safeMinutes = durationMinutes.coerceIn(1L, 5256000L)
        var code = generateReadableCode()
        while (dao.getKey(code) != null) {
            code = generateReadableCode()
        }

        val cloudResult = firestoreRepo.createLicense(
            keyCode = code,
            maxDevices = safeDevices,
            durationMinutes = safeMinutes,
            note = note
        )
        val summary = cloudResult.getOrElse {
            LicenseKeySummary(
                keyCode = code,
                maxDevices = safeDevices,
                durationMinutes = safeMinutes,
                createdAtMs = System.currentTimeMillis(),
                firstActivatedAtMs = null,
                expiresAtMs = null,
                boundDevices = emptyList(),
                isRevoked = false,
                note = note.trim().take(120)
            )
        }
        // Always persist locally too; keys are only ever deleted on explicit Admin delete.
        cacheLocally(summary)
        return Result.success(
            LicenseCreateOutcome(
                key = summary,
                syncedToCloud = cloudResult.isSuccess,
                cloudError = cloudResult.exceptionOrNull()?.localizedMessage
            )
        )
    }

    /**
     * Backfills any locally-created keys into Firestore if they are not yet present in the cloud stream.
     */
    suspend fun syncLocalKeysToCloud(cloudKeys: List<LicenseKeySummary>): Int {
        val cloudCodes = cloudKeys.map { it.keyCode }.toHashSet()
        val localKeys = localKeysFlow.first()
        var syncedCount = 0
        for (local in localKeys) {
            if (local.keyCode !in cloudCodes) {
                val res = firestoreRepo.createLicense(
                    keyCode = local.keyCode,
                    maxDevices = local.maxDevices,
                    durationMinutes = local.durationMinutes,
                    note = local.note,
                    createdAtMsOverride = local.createdAtMs,
                    firstActivatedAtMs = local.firstActivatedAtMs,
                    expiresAtMs = local.expiresAtMs,
                    boundDevices = local.boundDevices,
                    isRevoked = local.isRevoked
                )
                if (res.isSuccess) syncedCount++
            }
        }
        return syncedCount
    }

    suspend fun verifyAndActivateKey(
        rawInput: String,
        nowMs: Long = System.currentTimeMillis()
    ): LicenseValidationResult {
        val normalized = rawInput.trim().uppercase()
        if (normalized.isBlank()) {
            return LicenseValidationResult.Invalid("Please enter a license key.")
        }

        val cloudLookup = firestoreRepo.getLicenseByCode(normalized).getOrNull()
        val summary = cloudLookup ?: dao.getKey(normalized)?.toSummary()
            ?: return LicenseValidationResult.Invalid("Invalid or unrecognized license key.")

        if (summary.isRevoked) {
            cacheLocally(summary)
            return LicenseValidationResult.Invalid("This license key has been revoked.")
        }

        if (summary.expiresAtMs != null && nowMs >= summary.expiresAtMs) {
            cacheLocally(summary)
            return LicenseValidationResult.Invalid("This license key has expired (Admin can reset it).")
        }

        val deviceId = getCurrentDeviceId()
        val boundDevices = summary.boundDevices.toMutableList()
        val alreadyBound = boundDevices.contains(deviceId)
        if (!alreadyBound && boundDevices.size >= summary.maxDevices) {
            cacheLocally(summary)
            return LicenseValidationResult.Invalid(
                "Device limit reached (${boundDevices.size}/${summary.maxDevices} devices bound)."
            )
        }

        val updatedDevices = if (alreadyBound) boundDevices else (boundDevices + deviceId)
        val firstActivated = summary.firstActivatedAtMs ?: nowMs
        val expiresAt = summary.expiresAtMs ?: (firstActivated + summary.durationMinutes * 60_000L)

        if (!alreadyBound || summary.firstActivatedAtMs == null) {
            val cloudUpdate = firestoreRepo.bindDeviceToLicense(
                keyCode = summary.keyCode,
                boundDevices = updatedDevices,
                firstActivatedAtMs = firstActivated,
                expiresAtMs = expiresAt
            )
            if (cloudUpdate.isFailure && cloudLookup != null) {
                return LicenseValidationResult.Invalid(
                    cloudUpdate.exceptionOrNull()?.localizedMessage ?: "Cloud verification failed."
                )
            }
        }

        val updatedSummary = summary.copy(
            firstActivatedAtMs = firstActivated,
            expiresAtMs = expiresAt,
            boundDevices = updatedDevices
        )
        cacheLocally(updatedSummary)
        prefs.setActiveLicenseKey(updatedSummary.keyCode)
        return LicenseValidationResult.Valid(updatedSummary)
    }

    suspend fun checkExistingActiveKey(
        keyCode: String?,
        nowMs: Long = System.currentTimeMillis()
    ): LicenseValidationResult {
        if (keyCode.isNullOrBlank()) {
            return LicenseValidationResult.Invalid("No active license key.")
        }
        val normalized = keyCode.trim().uppercase()
        val cloudLookup = firestoreRepo.getLicenseByCode(normalized).getOrNull()
        val summary = cloudLookup ?: dao.getKey(normalized)?.toSummary()
            ?: return LicenseValidationResult.Invalid("License key was removed by Admin.")

        cacheLocally(summary)

        if (summary.isRevoked) {
            return LicenseValidationResult.Invalid("License key was revoked.")
        }
        if (summary.expiresAtMs != null && nowMs >= summary.expiresAtMs) {
            return LicenseValidationResult.Invalid("License key expired.")
        }
        val deviceId = getCurrentDeviceId()
        if (!summary.boundDevices.contains(deviceId)) {
            return LicenseValidationResult.Invalid("Key was reset or device authorization cleared.")
        }
        return LicenseValidationResult.Valid(summary)
    }

    suspend fun deactivateSession() {
        // Only clears active local session pointer; NEVER deletes key from Firestore or Room.
        prefs.setActiveLicenseKey(null)
    }

    suspend fun resetKey(keyCode: String): Result<Unit> {
        val cloudRes = firestoreRepo.resetLicense(keyCode)
        val existing = dao.getKey(keyCode)
        if (existing != null) {
            dao.upsertKey(
                existing.copy(
                    boundDeviceIdsJson = "[]",
                    firstActivatedAtMs = null,
                    expiresAtMs = null,
                    isRevoked = false
                )
            )
        }
        return cloudRes
    }

    suspend fun toggleRevoke(keyCode: String, revoked: Boolean): Result<Unit> {
        val cloudRes = firestoreRepo.toggleRevokeLicense(keyCode, revoked)
        val existing = dao.getKey(keyCode)
        if (existing != null) {
            dao.upsertKey(existing.copy(isRevoked = revoked))
        }
        return cloudRes
    }

    suspend fun deleteKey(keyCode: String): Result<Unit> {
        val cloudRes = firestoreRepo.deleteLicense(keyCode)
        dao.deleteKey(keyCode)
        return cloudRes
    }

    suspend fun cacheCloudKeysLocally(keys: List<LicenseKeySummary>) {
        keys.forEach { cacheLocally(it) }
    }

    private suspend fun cacheLocally(summary: LicenseKeySummary) {
        dao.upsertKey(
            LicenseKeyEntity(
                keyCode = summary.keyCode,
                maxDevices = summary.maxDevices,
                durationMinutes = summary.durationMinutes,
                createdAtMs = summary.createdAtMs,
                firstActivatedAtMs = summary.firstActivatedAtMs,
                expiresAtMs = summary.expiresAtMs,
                boundDeviceIdsJson = encodeDeviceIds(summary.boundDevices),
                isRevoked = summary.isRevoked,
                note = summary.note
            )
        )
    }

    private fun generateReadableCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        fun block(len: Int): String = buildString(len) {
            repeat(len) {
                append(alphabet[secureRandom.nextInt(alphabet.length)])
            }
        }
        return "SR-${block(4)}-${block(4)}-${block(4)}-${block(4)}"
    }

    private fun LicenseKeyEntity.toSummary(): LicenseKeySummary = LicenseKeySummary(
        keyCode = keyCode,
        maxDevices = maxDevices,
        durationMinutes = durationMinutes,
        createdAtMs = createdAtMs,
        firstActivatedAtMs = firstActivatedAtMs,
        expiresAtMs = expiresAtMs,
        boundDevices = parseDeviceIds(boundDeviceIdsJson),
        isRevoked = isRevoked,
        note = note
    )

    companion object {
        fun parseDeviceIds(json: String): List<String> = runCatching {
            val arr = JSONArray(json)
            List(arr.length()) { idx -> arr.getString(idx) }
        }.getOrDefault(emptyList())

        fun encodeDeviceIds(ids: List<String>): String {
            val arr = JSONArray()
            ids.distinct().forEach { arr.put(it) }
            return arr.toString()
        }

        fun formatDurationCompact(totalMinutes: Long): String {
            return when {
                totalMinutes < 60L -> "${totalMinutes}m"
                totalMinutes % 1440L == 0L -> "${totalMinutes / 1440L}d"
                totalMinutes % 60L == 0L -> "${totalMinutes / 60L}h"
                else -> "${totalMinutes / 60L}h ${totalMinutes % 60L}m"
            }
        }

        fun formatCountdown(remainingMs: Long): String {
            val totalSeconds = (remainingMs / 1000L).coerceAtLeast(0L)
            val days = totalSeconds / 86400L
            val hours = (totalSeconds % 86400L) / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return when {
                days > 0 -> String.format("%dd %02dh %02dm", days, hours, minutes)
                hours > 0 -> String.format("%02d:%02d:%02d", hours, minutes, seconds)
                else -> String.format("%02d:%02d", minutes, seconds)
            }
        }

        private const val ADMIN_SALT = "sr_termhost_admin_vault_salt_9f3a"
        private const val ADMIN_SHA256_HEX = "17406e2e6aab8ea48d87685023e3f5f9c5209f25fab3bf3ceefd0ec7bcf9fa1f"

        private fun hexToBytes(hex: String): ByteArray {
            val len = hex.length / 2
            return ByteArray(len) { idx ->
                val pos = idx * 2
                hex.substring(pos, pos + 2).toInt(16).toByte()
            }
        }
    }
}
