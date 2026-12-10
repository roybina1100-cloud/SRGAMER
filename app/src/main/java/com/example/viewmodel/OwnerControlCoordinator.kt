package com.example.viewmodel

import android.content.Context
import com.example.data.local.LicenseKeySummary
import com.example.data.local.LicenseManager
import com.example.data.remote.AdminControlPolicy
import com.example.data.remote.DevicePresenceInfo
import com.example.data.remote.RealtimeVaultSyncRepository
import com.example.engine.LogSeverity
import com.example.engine.TelegramBotEngine
import com.example.engine.WorkspaceProvisioner
import com.example.service.EngineRuntimeController

/**
 * Modular coordinator for Telegram Bot orchestration, Admin Policy cloud sync,
 * Device Shield control, and Vault/Requirements operations. Keeps MainViewModel concise.
 */
class OwnerControlCoordinator(
    private val appContext: Context,
    private val licenseManager: LicenseManager,
    private val rtdbRepo: RealtimeVaultSyncRepository,
    private val provisioner: WorkspaceProvisioner
) {
    val telegramBotEngine = TelegramBotEngine(licenseManager, rtdbRepo)

    suspend fun verifyAndSaveBotToken(
        rawToken: String,
        currentPolicy: AdminControlPolicy,
        savePolicy: suspend (AdminControlPolicy) -> Unit
    ): Pair<Boolean, String> {
        val trimmed = rawToken.trim()
        val result = telegramBotEngine.verifyBotToken(trimmed)
        return result.fold(
            onSuccess = { profile ->
                val updated = currentPolicy
                    .withBotToken(trimmed)
                    .copy(telegramBotUsername = profile.username)
                savePolicy(updated)
                val msg = "✅ Verified @${profile.username} (${profile.firstName}) & encrypted in Vault"
                EngineRuntimeController.appendLog("🤖 $msg", LogSeverity.SUCCESS)
                true to msg
            },
            onFailure = { err ->
                val msg = "❌ Bot token check failed: ${err.localizedMessage ?: "invalid token"}"
                EngineRuntimeController.appendLog(msg, LogSeverity.ERROR)
                false to msg
            }
        )
    }

    suspend fun setBotRunningState(
        enable: Boolean,
        shieldId: String,
        currentPolicy: AdminControlPolicy,
        policyProvider: () -> AdminControlPolicy,
        savePolicy: suspend (AdminControlPolicy) -> Unit
    ): String {
        val token = currentPolicy.decodedBotToken()
        if (enable && token.isBlank()) {
            return "⚠️ Paste and Verify your @BotFather token first."
        }
        val updated = currentPolicy.copy(telegramBotRunning = enable)
        savePolicy(updated)
        if (enable) {
            EngineRuntimeController.startTelegramBotLoop(
                context = appContext,
                shieldId = shieldId,
                botEngine = telegramBotEngine,
                policyProvider = policyProvider,
                onPolicyMutated = { mutated -> savePolicy(mutated) }
            )
            return "🤖 Telegram Bot started in background service"
        } else {
            EngineRuntimeController.stopTelegramBotLoop(appContext)
            return "■ Telegram Bot stopped"
        }
    }

    suspend fun quickGenerateAndSendBotKey(
        targetChatId: String?,
        policy: AdminControlPolicy
    ): Triple<String?, String, Boolean> {
        val outcomeRes = licenseManager.createLicenseKey(
            maxDevices = policy.userMaxDevices.coerceAtLeast(1),
            durationMinutes = policy.userAllowedDurationMinutes.coerceAtLeast(1L),
            note = targetChatId?.let { "Bot Direct -> $it" } ?: "Admin Quick Bot Key",
            prefix = policy.keyPrefix,
            allowUserReset = policy.allowUserKeyReset
        )
        return outcomeRes.fold(
            onSuccess = { out ->
                val key = out.key
                val token = policy.decodedBotToken()
                val chatLong = targetChatId?.trim()?.toLongOrNull()
                if (token.isNotBlank() && chatLong != null) {
                    val sent = telegramBotEngine.sendKeyToChat(token, chatLong, key)
                    if (sent.isSuccess) {
                        EngineRuntimeController.appendLog("🤖 Sent ${key.keyCode} to TG Chat $chatLong", LogSeverity.SUCCESS)
                        Triple(key.keyCode, "✅ Generated & sent ${key.keyCode} to $chatLong", true)
                    } else {
                        Triple(key.keyCode, "Generated ${key.keyCode} (TG send failed: ${sent.exceptionOrNull()?.localizedMessage})", true)
                    }
                } else {
                    EngineRuntimeController.appendLog("⚡ Generated quick VIP key ${key.keyCode}", LogSeverity.SUCCESS)
                    Triple(key.keyCode, "⚡ Generated ${key.keyCode} (synced to Firebase)", true)
                }
            },
            onFailure = { err ->
                Triple(null, "Key generation failed: ${err.localizedMessage ?: "error"}", false)
            }
        )
    }

    suspend fun postFreeDrop(
        target: String,
        title: String,
        body: String,
        includeKey: Boolean,
        devices: Int,
        durationMinutes: Long,
        buttonLabel: String,
        buttonUrl: String,
        policy: AdminControlPolicy
    ): Pair<String?, String> {
        val token = policy.decodedBotToken()
        if (token.isBlank()) {
            return null to "⚠️ Verify a Telegram Bot Token inside TG Bot tab first."
        }
        val generatedKey = if (includeKey) {
            licenseManager.createLicenseKey(
                maxDevices = devices.coerceAtLeast(1),
                durationMinutes = durationMinutes.coerceAtLeast(1L),
                note = "Free Telegram Drop",
                prefix = policy.keyPrefix,
                allowUserReset = policy.allowUserKeyReset
            ).getOrNull()?.key
        } else {
            null
        }
        val delivery = telegramBotEngine.sendFreeDropPost(
            token = token,
            targetChatOrChannel = target,
            title = title,
            bodyText = body,
            includedKey = generatedKey,
            buttonLabel = buttonLabel,
            buttonUrl = buttonUrl,
            adminChatIds = policy.adminChatIds
        )
        return delivery.fold(
            onSuccess = { count ->
                val note = generatedKey?.let { " with key ${it.keyCode}" }.orEmpty()
                EngineRuntimeController.appendLog("📢 Posted Free Drop$note to $count Telegram destination(s)", LogSeverity.SUCCESS)
                generatedKey?.keyCode to "✅ Posted Free Drop$note to $count Telegram destination(s)"
            },
            onFailure = { err ->
                generatedKey?.keyCode to "❌ Telegram post failed: ${err.localizedMessage ?: "check bot channel admin rights"}"
            }
        )
    }

    suspend fun sendAdminPanelToChat(chatId: Long, policy: AdminControlPolicy): String {
        val token = policy.decodedBotToken()
        if (token.isBlank()) return "⚠️ Save & verify a Bot Token first."
        return telegramBotEngine.sendAdminPanelToChat(token, chatId, policy).fold(
            onSuccess = { "✅ Admin Panel sent to Chat ID $chatId" },
            onFailure = { err -> "❌ Failed sending panel: ${err.localizedMessage ?: "error"}" }
        )
    }

    suspend fun reportDevicePresence(
        deviceId: String,
        shieldId: String,
        activeLicense: LicenseKeySummary?
    ) {
        if (shieldId.isBlank()) return
        val model = (android.os.Build.MODEL ?: "Android").take(32)
        rtdbRepo.reportDevicePresence(
            DevicePresenceInfo(
                shieldId = shieldId,
                deviceId = deviceId,
                deviceModel = model,
                activeKeyCode = activeLicense?.keyCode.orEmpty(),
                isVip = activeLicense != null && !activeLicense.isRevoked,
                isOnline = true,
                lastSeenMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun addRequirementAndSync(
        pkgSpec: String,
        syncOnlineFn: suspend (List<String>) -> Int
    ): Pair<Boolean, String> {
        val ok = provisioner.addCustomRequirement(pkgSpec)
        return if (ok) {
            val online = syncOnlineFn(listOf("requirements.txt"))
            val extra = if (online > 0) " & synced online" else ""
            true to "📦 Added & verified '$pkgSpec' in requirements.txt$extra"
        } else {
            false to "Enter a valid Python requirement package name."
        }
    }

    suspend fun removeRequirementAndSync(
        pkgSpec: String,
        syncOnlineFn: suspend (List<String>) -> Int
    ): String {
        provisioner.removeCustomRequirement(pkgSpec)
        syncOnlineFn(listOf("requirements.txt"))
        return "Removed '$pkgSpec' from requirements.txt"
    }
}
