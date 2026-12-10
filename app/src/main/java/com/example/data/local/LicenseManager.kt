package com.example.data.local

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import com.example.data.remote.AdminControlPolicy
import com.example.data.remote.FirestoreRepository
import com.example.data.remote.RealtimeVaultSyncRepository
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
    val note: String,
    val allowUserReset: Boolean = true,
    val resetCount: Int = 0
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

sealed interface LicenseResetOutcome {
    data class Success(val key: LicenseKeySummary) : LicenseResetOutcome
    data class Rejected(val reason: String) : LicenseResetOutcome
}

class LicenseManager(
    private val context: Context,
    private val dao: LicenseDao,
    private val prefs: AppPreferences,
    private val firestoreRepo: FirestoreRepository,
    private val rtdbRepo: RealtimeVaultSyncRepository? = null
) {
    private val secureRandom = SecureRandom()

    val localKeysFlow: Flow<List<LicenseKeySummary>> = dao.observeAllKeys().map { list ->
        list.map { it.toSummary() }
    }

    fun observeCloudLicenses(): Flow<List<LicenseKeySummary>> =
        firestoreRepo.observeLicenses()

    fun observeRealtimeLicenses(): Flow<List<LicenseKeySummary>>? =
        rtdbRepo?.observeLicenses()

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
        note: String = "",
        prefix: String = "SR",
        allowUserReset: Boolean = true
    ): Result<LicenseCreateOutcome> {
        val safeDevices = maxDevices.coerceIn(1, 1000)
        val safeMinutes = durationMinutes.coerceIn(1L, 5256000L)
        var code = generateReadableCode(prefix)
        while (dao.getKey(code) != null) {
            code = generateReadableCode(prefix)
        }

        val cloudResult = firestoreRepo.createLicense(
            keyCode = code,
            maxDevices = safeDevices,
            durationMinutes = safeMinutes,
            note = note,
            allowUserReset = allowUserReset,
            resetCount = 0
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
                note = note.trim().take(120),
                allowUserReset = allowUserReset,
                resetCount = 0
            )
        }
        val rtdbResult = rtdbRepo?.upsertLicense(summary)
        cacheLocally(summary)
        val isSynced = cloudResult.isSuccess || rtdbResult?.isSuccess == true
        val errMsg = if (isSynced) null else (rtdbResult?.exceptionOrNull()?.localizedMessage ?: cloudResult.exceptionOrNull()?.localizedMessage)
        return Result.success(
            LicenseCreateOutcome(
                key = summary,
                syncedToCloud = isSynced,
                cloudError = errMsg
            )
        )
    }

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
                    isRevoked = local.isRevoked,
                    allowUserReset = local.allowUserReset,
                    resetCount = local.resetCount
                )
                val rtdbRes = rtdbRepo?.upsertLicense(local)
                if (res.isSuccess || rtdbRes?.isSuccess == true) syncedCount++
            }
        }
        return syncedCount
    }

    suspend fun verifyAndActivateKey(
        rawInput: String,
        nowMs: Long = System.currentTimeMillis(),
        blockedShieldIds: Set<String> = emptySet()
    ): LicenseValidationResult {
        val normalized = rawInput.trim().uppercase()
        if (normalized.isBlank()) {
            return LicenseValidationResult.Invalid("Please enter a VIP or License key.")
        }

        val deviceId = getCurrentDeviceId()
        val shieldId = computeShieldId(deviceId)
        if (shieldId in blockedShieldIds || deviceId in blockedShieldIds) {
            rtdbRepo?.logTamperAlert(shieldId, "Blocked device attempted key activation ($normalized)")
            return LicenseValidationResult.Invalid("This Device Shield ($shieldId) is blocked by Admin.")
        }

        val firestoreLookup = firestoreRepo.getLicenseByCode(normalized).getOrNull()
        val rtdbLookup = if (firestoreLookup == null) {
            rtdbRepo?.getLicenseByCode(normalized)?.getOrNull()
        } else {
            null
        }
        val summary = firestoreLookup ?: rtdbLookup ?: dao.getKey(normalized)?.toSummary()
        if (summary == null) {
            rtdbRepo?.logTamperAlert(shieldId, "Invalid key attempt: $normalized")
            return LicenseValidationResult.Invalid("Invalid or unrecognized license key.")
        }

        if (summary.isRevoked) {
            cacheLocally(summary)
            return LicenseValidationResult.Invalid("This license key has been revoked.")
        }

        if (summary.expiresAtMs != null && nowMs >= summary.expiresAtMs) {
            cacheLocally(summary)
            return LicenseValidationResult.Invalid("This license key has expired (reset or renew).")
        }

        val boundDevices = summary.boundDevices.toMutableList()
        val alreadyBound = boundDevices.contains(deviceId) || boundDevices.contains(shieldId)
        if (!alreadyBound && boundDevices.size >= summary.maxDevices) {
            cacheLocally(summary)
            return LicenseValidationResult.Invalid(
                "Device limit reached (${boundDevices.size}/${summary.maxDevices} devices bound)."
            )
        }

        val updatedDevices = if (alreadyBound) boundDevices else (boundDevices + deviceId)
        val firstActivated = summary.firstActivatedAtMs ?: nowMs
        val expiresAt = summary.expiresAtMs ?: (firstActivated + summary.durationMinutes * 60_000L)
        val updatedSummary = summary.copy(
            firstActivatedAtMs = firstActivated,
            expiresAtMs = expiresAt,
            boundDevices = updatedDevices
        )

        if (!alreadyBound || summary.firstActivatedAtMs == null) {
            val fsUpdate = if (firestoreLookup != null) {
                firestoreRepo.bindDeviceToLicense(
                    keyCode = summary.keyCode,
                    boundDevices = updatedDevices,
                    firstActivatedAtMs = firstActivated,
                    expiresAtMs = expiresAt
                )
            } else {
                Result.failure(IllegalStateException("Firestore lookup absent"))
            }
            val rtdbUpdate = rtdbRepo?.upsertLicense(updatedSummary)
            if (firestoreLookup != null && fsUpdate.isFailure && rtdbUpdate?.isSuccess != true) {
                return LicenseValidationResult.Invalid(
                    fsUpdate.exceptionOrNull()?.localizedMessage ?: "Cloud verification failed."
                )
            }
        }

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
        val firestoreLookup = firestoreRepo.getLicenseByCode(normalized).getOrNull()
        val rtdbLookup = if (firestoreLookup == null) {
            rtdbRepo?.getLicenseByCode(normalized)?.getOrNull()
        } else {
            null
        }
        val summary = firestoreLookup ?: rtdbLookup ?: dao.getKey(normalized)?.toSummary()
            ?: return LicenseValidationResult.Invalid("License key was removed by Admin.")

        cacheLocally(summary)

        if (summary.isRevoked) {
            return LicenseValidationResult.Invalid("License key was revoked.")
        }
        if (summary.expiresAtMs != null && nowMs >= summary.expiresAtMs) {
            return LicenseValidationResult.Invalid("License key expired.")
        }
        val deviceId = getCurrentDeviceId()
        val shieldId = computeShieldId(deviceId)
        if (!summary.boundDevices.contains(deviceId) && !summary.boundDevices.contains(shieldId)) {
            return LicenseValidationResult.Invalid("Key was reset or device authorization cleared.")
        }
        return LicenseValidationResult.Valid(summary)
    }

    suspend fun resetKeyByUser(rawKey: String, policy: AdminControlPolicy): LicenseResetOutcome {
        if (!policy.allowUserKeyReset) {
            return LicenseResetOutcome.Rejected("User key self-reset is currently disabled by Admin.")
        }
        val code = rawKey.trim().uppercase()
        if (code.isBlank()) {
            return LicenseResetOutcome.Rejected("Provide a valid license key code to reset.")
        }
        val existing = firestoreRepo.getLicenseByCode(code).getOrNull()
            ?: rtdbRepo?.getLicenseByCode(code)?.getOrNull()
            ?: dao.getKey(code)?.toSummary()
            ?: return LicenseResetOutcome.Rejected("License key '$code' was not found.")

        if (existing.isRevoked) {
            return LicenseResetOutcome.Rejected("Revoked keys cannot be self-reset. Contact Admin.")
        }
        if (!existing.allowUserReset) {
            return LicenseResetOutcome.Rejected("Self-reset is locked on this key by Admin.")
        }
        if (existing.resetCount >= policy.userMaxResetsPerKey.coerceAtLeast(1)) {
            return LicenseResetOutcome.Rejected(
                "Reset quota reached (${existing.resetCount}/${policy.userMaxResetsPerKey}). Contact Admin."
            )
        }

        val updated = existing.copy(
            boundDevices = emptyList(),
            firstActivatedAtMs = null,
            expiresAtMs = null,
            isRevoked = false,
            resetCount = existing.resetCount + 1
        )
        firestoreRepo.resetLicense(code, updated.resetCount)
        rtdbRepo?.upsertLicense(updated)
        cacheLocally(updated)
        return LicenseResetOutcome.Success(updated)
    }

    suspend fun deactivateSession() {
        prefs.setActiveLicenseKey(null)
    }

    suspend fun resetKey(keyCode: String): Result<Unit> {
        val existing = dao.getKey(keyCode)?.toSummary()
            ?: rtdbRepo?.getLicenseByCode(keyCode)?.getOrNull()
        val nextCount = (existing?.resetCount ?: 0)
        val cloudRes = firestoreRepo.resetLicense(keyCode, nextCount)
        if (existing != null) {
            val resetSummary = existing.copy(
                boundDevices = emptyList(),
                firstActivatedAtMs = null,
                expiresAtMs = null,
                isRevoked = false
            )
            cacheLocally(resetSummary)
            rtdbRepo?.upsertLicense(resetSummary)
        }
        return cloudRes
    }

    suspend fun toggleRevoke(keyCode: String, revoked: Boolean): Result<Unit> {
        val cloudRes = firestoreRepo.toggleRevokeLicense(keyCode, revoked)
        val existing = dao.getKey(keyCode)
        if (existing != null) {
            val updated = existing.copy(isRevoked = revoked)
            dao.upsertKey(updated)
            rtdbRepo?.upsertLicense(updated.toSummary())
        }
        return cloudRes
    }

    suspend fun toggleKeyResettable(keyCode: String, allowReset: Boolean): Result<Unit> {
        val existing = dao.getKey(keyCode)?.toSummary()
            ?: rtdbRepo?.getLicenseByCode(keyCode)?.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Key not found"))
        val updated = existing.copy(allowUserReset = allowReset)
        cacheLocally(updated)
        rtdbRepo?.upsertLicense(updated)
        return Result.success(Unit)
    }

    suspend fun deleteKey(keyCode: String): Result<Unit> {
        val cloudRes = firestoreRepo.deleteLicense(keyCode)
        rtdbRepo?.deleteLicense(keyCode)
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
                note = summary.note,
                allowUserReset = summary.allowUserReset,
                resetCount = summary.resetCount
            )
        )
    }

    fun previewKeyPattern(prefix: String = "SR-GAMER"): String = generateReadableCode(prefix)

    private fun generateReadableCode(prefix: String = "SR"): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        fun block(len: Int): String = buildString(len) {
            repeat(len) {
                append(alphabet[secureRandom.nextInt(alphabet.length)])
            }
        }
        val cleanPrefix = prefix.trim().uppercase()
            .replace(Regex("[^A-Z0-9-]"), "")
            .trim('-')
            .ifBlank { "SR" }
        return if (cleanPrefix == "SR") {
            "SR-${block(4)}-${block(4)}-${block(4)}-${block(4)}"
        } else {
            "$cleanPrefix-${block(6)}"
        }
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
        note = note,
        allowUserReset = allowUserReset,
        resetCount = resetCount
    )

    companion object {
        fun computeShieldId(deviceId: String): String {
            if (deviceId.isBlank()) return "SHIELD-00000"
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(deviceId.toByteArray(StandardCharsets.UTF_8))
            val hex = hash.joinToString("") { "%02X".format(it) }
            return "SHIELD-${hex.take(5)}"
        }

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
