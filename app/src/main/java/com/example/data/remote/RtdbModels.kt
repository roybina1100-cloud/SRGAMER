package com.example.data.remote

import androidx.annotation.Keep
import com.example.data.local.SandboxConfig
import com.example.security.VaultCipher
import com.google.gson.annotations.SerializedName

/**
 * R8/ProGuard-safe Gson DTOs for Firebase Realtime Database ("admin-panel-d48f2").
 *
 * Follows Google Gson's Troubleshooting Guide (https://github.com/google/gson/blob/main/Troubleshooting.md):
 * 1) @Keep prevents R8 full-mode from stripping classes, fields, or constructors.
 * 2) Explicit @SerializedName ensures field names survive obfuscation/minification.
 * 3) Explicit zero-arg default constructors prevent sun.misc.Unsafe allocation pitfalls.
 */
@Keep
data class RtdbEncryptedLicense(
    @SerializedName("keyCode") val keyCode: String = "",
    @SerializedName("maxDevices") val maxDevices: Int = 1,
    @SerializedName("durationMinutes") val durationMinutes: Long = 60L,
    @SerializedName("createdAtMs") val createdAtMs: Long = 0L,
    @SerializedName("firstActivatedAtMs") val firstActivatedAtMs: Long = 0L,
    @SerializedName("expiresAtMs") val expiresAtMs: Long = 0L,
    @SerializedName("boundDevicesEnc") val boundDevicesEnc: String = "",
    @SerializedName("revoked") val revoked: Boolean = false,
    @SerializedName("noteEnc") val noteEnc: String = "",
    @SerializedName("allowUserReset") val allowUserReset: Boolean = true,
    @SerializedName("resetCount") val resetCount: Int = 0,
    @SerializedName("updatedAtMs") val updatedAtMs: Long = 0L
)

@Keep
data class RtdbEncryptedVaultModule(
    @SerializedName("slotId") val slotId: String = "",
    @SerializedName("encryptedName") val encryptedName: String = "",
    @SerializedName("encryptedPayload") val encryptedPayload: String = "",
    @SerializedName("sizeBytes") val sizeBytes: Int = 0,
    @SerializedName("deleted") val deleted: Boolean = false,
    @SerializedName("updatedAtMs") val updatedAtMs: Long = 0L
)

@Keep
data class AdminControlPolicy(
    @SerializedName("vipOnlyMode") val vipOnlyMode: Boolean = true,
    @SerializedName("terminalInputLock") val terminalInputLock: Boolean = false,
    @SerializedName("pauseRuntimeLaunches") val pauseRuntimeLaunches: Boolean = false,
    @SerializedName("maintenanceEnabled") val maintenanceEnabled: Boolean = false,
    @SerializedName("forceUpdateGate") val forceUpdateGate: Boolean = false,
    @SerializedName("minVersionCode") val minVersionCode: Int = 1,
    @SerializedName("userPanelAiAssistant") val userPanelAiAssistant: Boolean = false,
    @SerializedName("encryptionEnabled") val encryptionEnabled: Boolean = true,
    @SerializedName("autoInstallRequirements") val autoInstallRequirements: Boolean = true,
    @SerializedName("telegramBotTokenEnc") val telegramBotTokenEnc: String = "",
    @SerializedName("telegramBotUsername") val telegramBotUsername: String = "",
    @SerializedName("telegramBotRunning") val telegramBotRunning: Boolean = false,
    @SerializedName("multiDeviceFailover") val multiDeviceFailover: Boolean = true,
    @SerializedName("userAllowedDurationMinutes") val userAllowedDurationMinutes: Long = 1440L,
    @SerializedName("userMaxDevices") val userMaxDevices: Int = 1,
    @SerializedName("userMaxKeysPerUser") val userMaxKeysPerUser: Int = 1,
    @SerializedName("allowUserKeyReset") val allowUserKeyReset: Boolean = true,
    @SerializedName("userMaxResetsPerKey") val userMaxResetsPerKey: Int = 3,
    @SerializedName("keyPrefix") val keyPrefix: String = "SR-GAMER",
    @SerializedName("botWelcomeMessage") val botWelcomeMessage: String = DEFAULT_BOT_WELCOME,
    @SerializedName("adminChatIds") val adminChatIds: List<Long> = emptyList(),
    @SerializedName("webhookEndpointEnc") val webhookEndpointEnc: String = "",
    @SerializedName("vipTitle") val vipTitle: String = "Fully VIP Access",
    @SerializedName("vipSubtitle") val vipSubtitle: String = "Server-Verified Multi-Day VIP License",
    @SerializedName("freeDropBannerTitle") val freeDropBannerTitle: String = "Daily Free VIP Key Drop",
    @SerializedName("freeDropBannerSubtitle") val freeDropBannerSubtitle: String = "Daily fresh VIP keys posted inside our Official Telegram Channel!",
    @SerializedName("telegramChannelUrl") val telegramChannelUrl: String = "",
    @SerializedName("maintenanceMessage") val maintenanceMessage: String = SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE,
    @SerializedName("updatedAtMs") val updatedAtMs: Long = 0L
) {
    fun decodedBotToken(): String = if (telegramBotTokenEnc.isBlank()) "" else VaultCipher.decryptText(telegramBotTokenEnc)

    fun decodedWebhookEndpoint(): String = if (webhookEndpointEnc.isBlank()) "" else VaultCipher.decryptText(webhookEndpointEnc)

    fun withBotToken(plainToken: String): AdminControlPolicy {
        val clean = plainToken.trim()
        return copy(telegramBotTokenEnc = if (clean.isEmpty()) "" else VaultCipher.encryptText(clean))
    }

    fun withWebhookEndpoint(plainUrl: String): AdminControlPolicy {
        val clean = plainUrl.trim()
        return copy(webhookEndpointEnc = if (clean.isEmpty()) "" else VaultCipher.encryptText(clean))
    }

    companion object {
        const val DEFAULT_BOT_WELCOME =
            "Welcome to SR GAMER OWNER Key Bot! Tap below to generate or reset your SR-GAMER license key."
    }
}

@Keep
data class DevicePresenceInfo(
    @SerializedName("shieldId") val shieldId: String = "",
    @SerializedName("deviceId") val deviceId: String = "",
    @SerializedName("deviceModel") val deviceModel: String = "",
    @SerializedName("activeKeyCode") val activeKeyCode: String = "",
    @SerializedName("isVip") val isVip: Boolean = false,
    @SerializedName("isOnline") val isOnline: Boolean = true,
    @SerializedName("lastSeenMs") val lastSeenMs: Long = 0L
)

@Keep
data class BlockedDeviceRecord(
    @SerializedName("shieldId") val shieldId: String = "",
    @SerializedName("reason") val reason: String = "",
    @SerializedName("blockedAtMs") val blockedAtMs: Long = 0L
)

@Keep
data class TamperAlertRecord(
    @SerializedName("id") val id: String = "",
    @SerializedName("shieldId") val shieldId: String = "",
    @SerializedName("reason") val reason: String = "",
    @SerializedName("timestampMs") val timestampMs: Long = 0L,
    @SerializedName("read") val read: Boolean = false
)

@Keep
data class BotFailoverLease(
    @SerializedName("leaderShieldId") val leaderShieldId: String = "",
    @SerializedName("leaderModel") val leaderModel: String = "",
    @SerializedName("expiresAtMs") val expiresAtMs: Long = 0L,
    @SerializedName("updatedAtMs") val updatedAtMs: Long = 0L
)
