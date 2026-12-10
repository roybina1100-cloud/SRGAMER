package com.example.engine

import android.os.Build
import com.example.data.local.LicenseKeySummary
import com.example.data.local.LicenseManager
import com.example.data.local.LicenseResetOutcome
import com.example.data.local.SandboxConfig
import com.example.data.remote.AdminControlPolicy
import com.example.data.remote.RealtimeVaultSyncRepository
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class TelegramBotProfile(
    val id: Long,
    val username: String,
    val firstName: String
)

data class TelegramInlineButton(
    val text: String,
    val callbackData: String? = null,
    val url: String? = null
)

data class TelegramParsedCommand(
    val chatId: Long,
    val userId: Long,
    val username: String,
    val text: String,
    val callbackQueryId: String?,
    val callbackData: String?,
    val messageId: Long?
)

/**
 * Real Telegram Bot API Engine powered by OkHttp long-polling (`getUpdates`) with
 * RTDB multi-device leader failover, animated editMessageText sequences, inline keyboards,
 * configurable User key generation/self-reset quotas, and `/admin` live remote control.
 */
class TelegramBotEngine(
    private val licenseManager: LicenseManager,
    private val rtdbRepo: RealtimeVaultSyncRepository,
    private val gson: Gson = RealtimeVaultSyncRepository.createConfiguredGson()
) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val userIssuedKeys = ConcurrentHashMap<Long, MutableList<String>>()
    private val awaitingResetKeyInput = ConcurrentHashMap<Long, Boolean>()
    private val knownChatIds = ConcurrentHashMap.newKeySet<Long>()

    suspend fun verifyBotToken(rawToken: String): Result<TelegramBotProfile> = withContext(Dispatchers.IO) {
        val token = rawToken.trim()
        if (token.isBlank() || !token.contains(":")) {
            return@withContext Result.failure(IllegalArgumentException("Enter a valid @BotFather token."))
        }
        runCatching {
            val req = Request.Builder()
                .url("$TG_API_BASE$token/getMe")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Telegram API HTTP ${resp.code}: ${extractDescription(body)}")
                }
                val root = JsonParser.parseString(body).asJsonObject
                if (!root.get("ok").asBoolean) {
                    error(root.get("description")?.asString ?: "Bot verification failed")
                }
                val result = root.getAsJsonObject("result")
                TelegramBotProfile(
                    id = result.get("id").asLong,
                    username = result.get("username")?.asString.orEmpty(),
                    firstName = result.get("first_name")?.asString ?: "SR Bot"
                )
            }
        }
    }

    suspend fun sendAdminPanelToChat(
        token: String,
        chatId: Long,
        policy: AdminControlPolicy
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext Result.failure(IllegalStateException("Bot token missing"))
        val rows = buildAdminPanelKeyboard(policy)
        val text = buildAdminPanelText(policy)
        sendMessage(token, chatId, text, rows).map { Unit }
    }

    suspend fun sendKeyToChat(
        token: String,
        chatId: Long,
        key: LicenseKeySummary
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext Result.failure(IllegalStateException("Bot token missing"))
        val dur = LicenseManager.formatDurationCompact(key.durationMinutes)
        val resetNote = if (key.allowUserReset) "Allowed" else "Locked"
        val text = buildString {
            appendLine("🔐 *SR GAMER OWNER • VIP LICENSE KEY*")
            appendLine()
            appendLine("🔑 Key: `${key.keyCode}`")
            appendLine("⏳ Duration: *$dur*")
            appendLine("📱 Max Devices: *${key.maxDevices}*")
            appendLine("🔄 Self-Reset: *$resetNote*")
            if (key.note.isNotBlank()) appendLine("🏷 Note: ${escapeMarkdown(key.note)}")
            appendLine()
            appendLine("_Paste this key inside SR GAMER OWNER VIP Key gate to unlock._")
        }
        sendMessage(token, chatId, text, emptyList()).map { Unit }
    }

    suspend fun sendFreeDropPost(
        token: String,
        targetChatOrChannel: String,
        title: String,
        bodyText: String,
        includedKey: LicenseKeySummary?,
        buttonLabel: String,
        buttonUrl: String,
        adminChatIds: List<Long>
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext Result.failure(IllegalStateException("Verify bot token first"))
        val composed = buildString {
            appendLine("⚡ *${escapeMarkdown(title.ifBlank { "DAILY FREE VIP KEY DROP" })}*")
            appendLine()
            if (bodyText.isNotBlank()) {
                appendLine(escapeMarkdown(bodyText.trim()))
                appendLine()
            }
            if (includedKey != null) {
                val dur = LicenseManager.formatDurationCompact(includedKey.durationMinutes)
                appendLine("🔑 *VIP Key:* `${includedKey.keyCode}`")
                appendLine("📱 *Slots:* ${includedKey.maxDevices} Device(s)  •  ⏳ *Valid:* $dur")
                appendLine()
            }
            appendLine("_Powered by SR GAMER OWNER Cloud Vault_")
        }
        val cleanBtnUrl = SandboxConfig.normalizeTelegramUrl(buttonUrl)
        val keyboard = if (buttonLabel.isNotBlank() && cleanBtnUrl.startsWith("http")) {
            listOf(listOf(TelegramInlineButton(text = "🚀 $buttonLabel", url = cleanBtnUrl)))
        } else {
            emptyList()
        }

        val targets = linkedSetOf<String>()
        val cleanTarget = targetChatOrChannel.trim()
        if (cleanTarget.isNotBlank()) {
            val normalizedTarget = if (cleanTarget.startsWith("@") || cleanTarget.startsWith("-") || cleanTarget.all { it.isDigit() }) {
                cleanTarget
            } else if (cleanTarget.contains("t.me/", ignoreCase = true)) {
                "@" + cleanTarget.substringAfterLast('/').substringBefore('?')
            } else {
                "@$cleanTarget"
            }
            targets += normalizedTarget
        }
        if (targets.isEmpty()) {
            adminChatIds.forEach { targets += it.toString() }
        }
        if (targets.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Set a Telegram Channel link or Bot Admin Chat ID first"))
        }

        var delivered = 0
        var lastError: Throwable? = null
        targets.forEach { dest ->
            val res = sendMessageRawTarget(token, dest, composed, keyboard)
            if (res.isSuccess) delivered++ else lastError = res.exceptionOrNull()
        }
        if (delivered > 0) Result.success(delivered)
        else Result.failure(lastError ?: IllegalStateException("Telegram post delivery failed"))
    }

    /**
     * Long-running background polling loop. Coordinates leader lease in RTDB when Multi-Device Auto-Failover
     * is enabled so only one live device replies to Telegram updates at a time.
     */
    suspend fun runBotPollingLoop(
        shieldId: String,
        policyProvider: () -> AdminControlPolicy,
        onPolicyMutated: suspend (AdminControlPolicy) -> Unit,
        onFailoverStatus: (String) -> Unit,
        onLog: (String, LogSeverity) -> Unit
    ) {
        var offset = 0L
        val modelName = (Build.MODEL ?: "Android").take(24)
        onLog("🤖 Telegram Bot Engine background polling initialized ($shieldId)", LogSeverity.ACCENT)

        while (true) {
            val policy = policyProvider()
            val token = policy.decodedBotToken()
            if (!policy.telegramBotRunning || token.isBlank()) {
                break
            }

            if (policy.multiDeviceFailover) {
                val lease = rtdbRepo.tryAcquireOrRenewBotLease(shieldId, modelName)
                val isLeader = lease.leaderShieldId == shieldId
                onFailoverStatus(
                    if (isLeader) "ACTIVE LEADER • ${lease.leaderModel} ($shieldId)"
                    else "STANDBY FAILOVER • ${lease.leaderModel} (${lease.leaderShieldId})"
                )
                if (!isLeader) {
                    delay(4500L)
                    continue
                }
            } else {
                onFailoverStatus("DIRECT BOT LEADER • $modelName ($shieldId)")
            }

            try {
                val updates = fetchUpdates(token, offset)
                for (update in updates) {
                    val updateId = update.first
                    if (updateId >= offset) offset = updateId + 1L
                    val parsed = update.second ?: continue
                    knownChatIds += parsed.chatId
                    handleIncomingTelegramCommand(
                        token = token,
                        parsed = parsed,
                        policyProvider = policyProvider,
                        onPolicyMutated = onPolicyMutated,
                        onLog = onLog
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onLog("⚠️ Telegram Bot poll notice: ${e.localizedMessage ?: "retrying"}", LogSeverity.WARNING)
                delay(3000L)
            }
        }
        rtdbRepo.releaseBotLease(shieldId)
        onFailoverStatus("BOT STOPPED")
    }

    private suspend fun handleIncomingTelegramCommand(
        token: String,
        parsed: TelegramParsedCommand,
        policyProvider: () -> AdminControlPolicy,
        onPolicyMutated: suspend (AdminControlPolicy) -> Unit,
        onLog: (String, LogSeverity) -> Unit
    ) {
        val policy = policyProvider()
        val isAdmin = parsed.userId in policy.adminChatIds || parsed.chatId in policy.adminChatIds
        parsed.callbackQueryId?.let { answerCallback(token, it) }

        val cb = parsed.callbackData
        if (!cb.isNullOrBlank()) {
            when {
                cb == CB_GEN_KEY -> handleAnimatedUserKeyGeneration(token, parsed, policy, onLog)
                cb == CB_RESET_PROMPT -> handleUserResetPrompt(token, parsed, policy)
                cb.startsWith(CB_RESET_PREFIX) -> {
                    val code = cb.removePrefix(CB_RESET_PREFIX)
                    handleAnimatedKeyReset(token, parsed.chatId, parsed.messageId, code, policy, isAdmin, onLog)
                }
                cb == CB_MY_STATUS -> handleMyStatus(token, parsed, policy)
                cb == CB_ADMIN_HOME && isAdmin -> {
                    editOrSend(token, parsed.chatId, parsed.messageId, buildAdminPanelText(policy), buildAdminPanelKeyboard(policy))
                }
                cb == CB_USER_HOME -> {
                    editOrSend(token, parsed.chatId, parsed.messageId, buildWelcomeText(policy), buildUserPanelKeyboard(policy, isAdmin))
                }
                cb == CB_ADM_TOGGLE_MAINT && isAdmin -> {
                    val updated = policy.copy(maintenanceEnabled = !policy.maintenanceEnabled)
                    onPolicyMutated(updated)
                    onLog("🤖 Telegram Admin ${parsed.chatId} set Maintenance=${updated.maintenanceEnabled}", LogSeverity.ACCENT)
                    editOrSend(token, parsed.chatId, parsed.messageId, buildAdminPanelText(updated), buildAdminPanelKeyboard(updated))
                }
                cb == CB_ADM_TOGGLE_RESET && isAdmin -> {
                    val updated = policy.copy(allowUserKeyReset = !policy.allowUserKeyReset)
                    onPolicyMutated(updated)
                    editOrSend(token, parsed.chatId, parsed.messageId, buildAdminPanelText(updated), buildAdminPanelKeyboard(updated))
                }
                cb == CB_ADM_TOGGLE_VIP && isAdmin -> {
                    val updated = policy.copy(vipOnlyMode = !policy.vipOnlyMode)
                    onPolicyMutated(updated)
                    editOrSend(token, parsed.chatId, parsed.messageId, buildAdminPanelText(updated), buildAdminPanelKeyboard(updated))
                }
                cb == CB_ADM_GEN_1D && isAdmin -> {
                    handleAnimatedAdminKeyGen(token, parsed, policy, days = 1, devices = 1, onLog = onLog)
                }
                cb == CB_ADM_GEN_7D && isAdmin -> {
                    handleAnimatedAdminKeyGen(token, parsed, policy, days = 7, devices = 2, onLog = onLog)
                }
                cb == CB_ADM_STATS && isAdmin -> {
                    val statsText = buildString {
                        appendLine("📊 *SR GAMER OWNER • LIVE STATUS*")
                        appendLine()
                        appendLine("🛡 *VIP-Only:* ${if (policy.vipOnlyMode) "ON" else "OFF"}")
                        appendLine("🛠 *Maintenance:* ${if (policy.maintenanceEnabled) "ON" else "OFF"}")
                        appendLine("🔄 *User Self-Reset:* ${if (policy.allowUserKeyReset) "ON" else "OFF"}")
                        appendLine("🔐 *Vault Encryption:* ${if (policy.encryptionEnabled) "AES-256 ON" else "STANDARD"}")
                        appendLine("🤖 *Active Bot Chats:* ${knownChatIds.size}")
                    }
                    editOrSend(token, parsed.chatId, parsed.messageId, statsText, buildAdminPanelKeyboard(policy))
                }
            }
            return
        }

        val text = parsed.text.trim()
        when {
            text.equals("/start", ignoreCase = true) || text.equals("/menu", ignoreCase = true) -> {
                awaitingResetKeyInput.remove(parsed.chatId)
                sendMessage(
                    token = token,
                    chatId = parsed.chatId,
                    text = buildWelcomeText(policy),
                    keyboard = buildUserPanelKeyboard(policy, isAdmin)
                )
            }
            text.equals("/admin", ignoreCase = true) -> {
                if (isAdmin) {
                    sendMessage(token, parsed.chatId, buildAdminPanelText(policy), buildAdminPanelKeyboard(policy))
                } else {
                    sendMessage(token, parsed.chatId, "🔒 Unauthorized. Ask the Owner to authorize Chat ID `${parsed.userId}`.", emptyList())
                }
            }
            text.startsWith("/reset", ignoreCase = true) -> {
                val arg = text.substringAfter("/reset", "").trim()
                if (arg.isBlank()) {
                    handleUserResetPrompt(token, parsed, policy)
                } else {
                    handleAnimatedKeyReset(token, parsed.chatId, null, arg, policy, isAdmin, onLog)
                }
            }
            text.startsWith("/channel", ignoreCase = true) && isAdmin -> {
                val url = text.substringAfter("/channel", "").trim()
                val normalized = SandboxConfig.normalizeTelegramUrl(url)
                if (normalized.isBlank()) {
                    sendMessage(token, parsed.chatId, "Usage: `/channel https://t.me/your_channel`", emptyList())
                } else {
                    val updated = policy.copy(telegramChannelUrl = normalized)
                    onPolicyMutated(updated)
                    sendMessage(token, parsed.chatId, "✅ Official Telegram Channel updated to:\n$normalized", buildAdminPanelKeyboard(updated))
                }
            }
            text.startsWith("/gen", ignoreCase = true) && isAdmin -> {
                val parts = text.split(Regex("\\s+")).drop(1)
                val days = parts.getOrNull(0)?.toLongOrNull()?.coerceIn(1L, 365L) ?: 1L
                val devs = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 100) ?: 1
                val note = parts.drop(2).joinToString(" ").ifBlank { "TG Admin VIP" }
                val res = licenseManager.createLicenseKey(devs, days * 1440L, note, policy.keyPrefix, true)
                res.onSuccess { out ->
                    onLog("🤖 TG Admin generated ${out.key.keyCode} (${days}d, $devs dev)", LogSeverity.SUCCESS)
                    sendKeyToChat(token, parsed.chatId, out.key)
                }
            }
            text.startsWith("/broadcast", ignoreCase = true) && isAdmin -> {
                val msg = text.substringAfter("/broadcast", "").trim()
                if (msg.isNotBlank()) {
                    val targets = (knownChatIds + policy.adminChatIds).distinct()
                    var sent = 0
                    targets.forEach { dest ->
                        if (sendMessage(token, dest, "📢 *ANNOUNCEMENT*\n\n${escapeMarkdown(msg)}", emptyList()).isSuccess) {
                            sent++
                        }
                    }
                    sendMessage(token, parsed.chatId, "✅ Broadcast delivered to $sent chat(s).", emptyList())
                }
            }
            awaitingResetKeyInput.remove(parsed.chatId) == true && text.contains("-") -> {
                handleAnimatedKeyReset(token, parsed.chatId, null, text, policy, isAdmin, onLog)
            }
            else -> {
                sendMessage(
                    token = token,
                    chatId = parsed.chatId,
                    text = buildWelcomeText(policy),
                    keyboard = buildUserPanelKeyboard(policy, isAdmin)
                )
            }
        }
    }

    private suspend fun handleAnimatedUserKeyGeneration(
        token: String,
        parsed: TelegramParsedCommand,
        policy: AdminControlPolicy,
        onLog: (String, LogSeverity) -> Unit
    ) {
        if (policy.maintenanceEnabled && parsed.userId !in policy.adminChatIds) {
            sendMessage(token, parsed.chatId, "🛠️ *Server Under Maintenance*\n${escapeMarkdown(policy.maintenanceMessage)}", emptyList())
            return
        }
        val existingList = userIssuedKeys.getOrPut(parsed.userId) { mutableListOf() }
        if (existingList.size >= policy.userMaxKeysPerUser.coerceAtLeast(1)) {
            sendMessage(
                token,
                parsed.chatId,
                "⚠️ Key limit reached (${existingList.size}/${policy.userMaxKeysPerUser} key(s)).\nUse *🔄 Reset My Key* to re-bind your existing key:\n`${existingList.last()}`",
                buildUserPanelKeyboard(policy, parsed.userId in policy.adminChatIds)
            )
            return
        }

        val frameMsgId = sendAnimatedProgressFrames(
            token = token,
            chatId = parsed.chatId,
            frames = listOf(
                "⏳ *Initializing SR Cloud Vault...*",
                "⚡ *Forging encrypted ${policy.keyPrefix} key...*"
            )
        )
        val outcome = licenseManager.createLicenseKey(
            maxDevices = policy.userMaxDevices.coerceAtLeast(1),
            durationMinutes = policy.userAllowedDurationMinutes.coerceAtLeast(1L),
            note = "TG:${parsed.username.ifBlank { parsed.userId.toString() }}",
            prefix = policy.keyPrefix,
            allowUserReset = policy.allowUserKeyReset
        )
        outcome.onSuccess { res ->
            existingList += res.key.keyCode
            onLog("🤖 Bot issued ${res.key.keyCode} to TG user ${parsed.userId}", LogSeverity.SUCCESS)
            val dur = LicenseManager.formatDurationCompact(res.key.durationMinutes)
            val finalMsg = buildString {
                appendLine("✅ *SR GAMER OWNER KEY READY!*")
                appendLine()
                appendLine("🔑 *License Key:* `${res.key.keyCode}`")
                appendLine("⏳ *Duration:* $dur")
                appendLine("📱 *Max Devices:* ${res.key.maxDevices}")
                appendLine("🔄 *Self-Reset:* ${if (policy.allowUserKeyReset) "Enabled (${policy.userMaxResetsPerKey} max)" else "Disabled"}")
                appendLine()
                appendLine("_Tap to copy your key and paste it in the app VIP gate._")
            }
            val kb = buildList {
                if (policy.allowUserKeyReset) {
                    add(listOf(TelegramInlineButton("🔄 Reset This Key", callbackData = "$CB_RESET_PREFIX${res.key.keyCode}")))
                }
                add(listOf(TelegramInlineButton("⬅ Back to Menu", callbackData = CB_USER_HOME)))
            }
            editOrSend(token, parsed.chatId, frameMsgId, finalMsg, kb)
        }.onFailure { err ->
            editOrSend(token, parsed.chatId, frameMsgId, "❌ Failed to forge key: ${escapeMarkdown(err.localizedMessage ?: "error")}", emptyList())
        }
    }

    private suspend fun handleAnimatedAdminKeyGen(
        token: String,
        parsed: TelegramParsedCommand,
        policy: AdminControlPolicy,
        days: Long,
        devices: Int,
        onLog: (String, LogSeverity) -> Unit
    ) {
        val frameId = sendAnimatedProgressFrames(
            token,
            parsed.chatId,
            listOf("⏳ *Generating VIP Admin Key...*", "🔐 *Syncing to Firebase Vault...*")
        )
        licenseManager.createLicenseKey(
            maxDevices = devices,
            durationMinutes = days * 1440L,
            note = "TG Admin VIP (${days}d)",
            prefix = policy.keyPrefix,
            allowUserReset = true
        ).onSuccess { res ->
            onLog("🤖 TG Admin generated VIP key ${res.key.keyCode}", LogSeverity.SUCCESS)
            val msg = "✅ *VIP KEY GENERATED*\n\n🔑 `${res.key.keyCode}`\n⏳ *Valid:* ${days}d  •  📱 *Devices:* $devices"
            editOrSend(token, parsed.chatId, frameId, msg, buildAdminPanelKeyboard(policy))
        }
    }

    private suspend fun handleUserResetPrompt(
        token: String,
        parsed: TelegramParsedCommand,
        policy: AdminControlPolicy
    ) {
        if (!policy.allowUserKeyReset) {
            sendMessage(token, parsed.chatId, "🔒 Key self-reset is currently disabled by Admin.", buildUserPanelKeyboard(policy, parsed.userId in policy.adminChatIds))
            return
        }
        awaitingResetKeyInput[parsed.chatId] = true
        val keys = userIssuedKeys[parsed.userId].orEmpty()
        val kb = buildList {
            keys.takeLast(3).forEach { code ->
                add(listOf(TelegramInlineButton("🔄 Reset $code", callbackData = "$CB_RESET_PREFIX$code")))
            }
            add(listOf(TelegramInlineButton("⬅ Back", callbackData = CB_USER_HOME)))
        }
        sendMessage(
            token = token,
            chatId = parsed.chatId,
            text = "🔄 *RESET LICENSE KEY*\n\nSend `/reset YOUR-KEY-HERE` or reply with your key code below (or tap one of your keys):",
            keyboard = kb
        )
    }

    private suspend fun handleAnimatedKeyReset(
        token: String,
        chatId: Long,
        msgId: Long?,
        rawKey: String,
        policy: AdminControlPolicy,
        isAdmin: Boolean,
        onLog: (String, LogSeverity) -> Unit
    ) {
        val frameId = msgId ?: sendAnimatedProgressFrames(
            token,
            chatId,
            listOf("⏳ *Checking device binding...*", "🔄 *Clearing Shield ID lock...*")
        )
        val outcome = if (isAdmin) {
            val clean = rawKey.trim().uppercase()
            val res = licenseManager.resetKey(clean)
            if (res.isSuccess) {
                LicenseResetOutcome.Success(
                    LicenseKeySummary(clean, 1, 60L, 0L, null, null, emptyList(), false, "")
                )
            } else {
                LicenseResetOutcome.Rejected("Could not reset $clean")
            }
        } else {
            licenseManager.resetKeyByUser(rawKey, policy)
        }
        when (outcome) {
            is LicenseResetOutcome.Success -> {
                onLog("🔄 Telegram reset applied for ${outcome.key.keyCode} (chat $chatId)", LogSeverity.ACCENT)
                val okText = "✅ *KEY RESET COMPLETE!*\n\n🔑 `${outcome.key.keyCode}`\n📱 Device binding cleared cleanly — ready to activate again."
                editOrSend(token, chatId, frameId, okText, buildUserPanelKeyboard(policy, isAdmin))
            }
            is LicenseResetOutcome.Rejected -> {
                editOrSend(token, chatId, frameId, "❌ *Reset Denied*\n${escapeMarkdown(outcome.reason)}", buildUserPanelKeyboard(policy, isAdmin))
            }
        }
    }

    private suspend fun handleMyStatus(
        token: String,
        parsed: TelegramParsedCommand,
        policy: AdminControlPolicy
    ) {
        val keys = userIssuedKeys[parsed.userId].orEmpty()
        val msg = buildString {
            appendLine("🛡 *YOUR KEY QUOTA & STATUS*")
            appendLine()
            appendLine("🆔 *Telegram ID:* `${parsed.userId}`")
            appendLine("🎟 *Keys Issued:* ${keys.size}/${policy.userMaxKeysPerUser}")
            appendLine("⏳ *Allowed Duration:* ${LicenseManager.formatDurationCompact(policy.userAllowedDurationMinutes)}")
            appendLine("📱 *Max Devices:* ${policy.userMaxDevices}")
            appendLine("🔄 *Self-Reset:* ${if (policy.allowUserKeyReset) "Allowed (${policy.userMaxResetsPerKey}x)" else "Locked"}")
            if (keys.isNotEmpty()) {
                appendLine()
                appendLine("*Recent Keys:*")
                keys.takeLast(3).forEach { appendLine("• `$it`") }
            }
        }
        editOrSend(token, parsed.chatId, parsed.messageId, msg, buildUserPanelKeyboard(policy, parsed.userId in policy.adminChatIds))
    }

    private fun buildWelcomeText(policy: AdminControlPolicy): String = buildString {
        appendLine("👑 *SR GAMER OWNER • CLOUD KEY BOT*")
        appendLine()
        appendLine(escapeMarkdown(policy.botWelcomeMessage.ifBlank { AdminControlPolicy.DEFAULT_BOT_WELCOME }))
        appendLine()
        appendLine("⚡ *Allowed Plan:* ${LicenseManager.formatDurationCompact(policy.userAllowedDurationMinutes)}  •  📱 ${policy.userMaxDevices} Device(s)")
    }

    private fun buildAdminPanelText(policy: AdminControlPolicy): String = buildString {
        appendLine("👑 *ADMIN CONTROL PANEL (LIVE)*")
        appendLine()
        appendLine("🔑 *VIP-Only Mode:* ${if (policy.vipOnlyMode) "✅ ON" else "❌ OFF"}")
        appendLine("🛠 *Maintenance:* ${if (policy.maintenanceEnabled) "⚠️ ON" else "✅ OFF"}")
        appendLine("🔄 *User Self-Reset:* ${if (policy.allowUserKeyReset) "✅ ON (${policy.userMaxResetsPerKey}x)" else "🔒 OFF"}")
        appendLine("📢 *Channel:* ${policy.telegramChannelUrl.ifBlank { "Not configured" }}")
        appendLine()
        appendLine("_Commands: /gen <days> <dev> <note>  •  /channel <url>  •  /broadcast <text>_")
    }

    private fun buildUserPanelKeyboard(policy: AdminControlPolicy, isAdmin: Boolean): List<List<TelegramInlineButton>> {
        val rows = mutableListOf<List<TelegramInlineButton>>()
        rows += listOf(
            TelegramInlineButton("⚡ Generate Key", callbackData = CB_GEN_KEY),
            TelegramInlineButton("🔄 Reset My Key", callbackData = CB_RESET_PROMPT)
        )
        val chUrl = SandboxConfig.normalizeTelegramUrl(policy.telegramChannelUrl)
        val secondRow = mutableListOf(TelegramInlineButton("🛡 My Status", callbackData = CB_MY_STATUS))
        if (chUrl.startsWith("http")) {
            secondRow += TelegramInlineButton("📢 Official Channel", url = chUrl)
        }
        rows += secondRow
        if (isAdmin) {
            rows += listOf(TelegramInlineButton("👑 Open Admin Panel", callbackData = CB_ADMIN_HOME))
        }
        return rows
    }

    private fun buildAdminPanelKeyboard(policy: AdminControlPolicy): List<List<TelegramInlineButton>> = listOf(
        listOf(
            TelegramInlineButton("⚡ VIP Key (1d • 1 Dev)", callbackData = CB_ADM_GEN_1D),
            TelegramInlineButton("💎 VIP Key (7d • 2 Dev)", callbackData = CB_ADM_GEN_7D)
        ),
        listOf(
            TelegramInlineButton(
                if (policy.maintenanceEnabled) "🛠 Maint: ON" else "🛠 Maint: OFF",
                callbackData = CB_ADM_TOGGLE_MAINT
            ),
            TelegramInlineButton(
                if (policy.allowUserKeyReset) "🔄 Reset: ON" else "🔄 Reset: OFF",
                callbackData = CB_ADM_TOGGLE_RESET
            )
        ),
        listOf(
            TelegramInlineButton(
                if (policy.vipOnlyMode) "🔑 VIP Mode: ON" else "🔑 VIP Mode: OFF",
                callbackData = CB_ADM_TOGGLE_VIP
            ),
            TelegramInlineButton("📊 Server Stats", callbackData = CB_ADM_STATS)
        ),
        listOf(
            TelegramInlineButton("⬅ User View", callbackData = CB_USER_HOME)
        )
    )

    private suspend fun sendAnimatedProgressFrames(
        token: String,
        chatId: Long,
        frames: List<String>
    ): Long? {
        if (frames.isEmpty()) return null
        val firstId = sendMessage(token, chatId, frames.first(), emptyList()).getOrNull()
        for (i in 1 until frames.size) {
            delay(320L)
            if (firstId != null) {
                editMessage(token, chatId, firstId, frames[i], emptyList())
            }
        }
        delay(280L)
        return firstId
    }

    private suspend fun editOrSend(
        token: String,
        chatId: Long,
        msgId: Long?,
        text: String,
        keyboard: List<List<TelegramInlineButton>>
    ) {
        if (msgId != null) {
            val edited = editMessage(token, chatId, msgId, text, keyboard)
            if (edited.isSuccess) return
        }
        sendMessage(token, chatId, text, keyboard)
    }

    private fun fetchUpdates(token: String, offset: Long): List<Pair<Long, TelegramParsedCommand?>> {
        val url = "$TG_API_BASE$token/getUpdates?offset=$offset&timeout=18&allowed_updates=%5B%22message%22%2C%22callback_query%22%5D"
        val req = Request.Builder().url(url).get().build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) return emptyList()
            val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return emptyList()
            if (root.get("ok")?.asBoolean != true) return emptyList()
            val arr = root.getAsJsonArray("result") ?: return emptyList()
            return arr.mapNotNull { el ->
                val obj = el.asJsonObject
                val updateId = obj.get("update_id")?.asLong ?: return@mapNotNull null
                val parsed = parseUpdate(obj)
                updateId to parsed
            }
        }
    }

    private fun parseUpdate(obj: JsonObject): TelegramParsedCommand? {
        obj.getAsJsonObject("callback_query")?.let { cb ->
            val msg = cb.getAsJsonObject("message") ?: return null
            val from = cb.getAsJsonObject("from") ?: return null
            val chat = msg.getAsJsonObject("chat") ?: return null
            return TelegramParsedCommand(
                chatId = chat.get("id").asLong,
                userId = from.get("id").asLong,
                username = from.get("username")?.asString.orEmpty(),
                text = "",
                callbackQueryId = cb.get("id")?.asString,
                callbackData = cb.get("data")?.asString,
                messageId = msg.get("message_id")?.asLong
            )
        }
        obj.getAsJsonObject("message")?.let { msg ->
            val chat = msg.getAsJsonObject("chat") ?: return null
            val from = msg.getAsJsonObject("from")
            return TelegramParsedCommand(
                chatId = chat.get("id").asLong,
                userId = from?.get("id")?.asLong ?: chat.get("id").asLong,
                username = from?.get("username")?.asString.orEmpty(),
                text = msg.get("text")?.asString.orEmpty(),
                callbackQueryId = null,
                callbackData = null,
                messageId = msg.get("message_id")?.asLong
            )
        }
        return null
    }

    private fun sendMessage(
        token: String,
        chatId: Long,
        text: String,
        keyboard: List<List<TelegramInlineButton>>
    ): Result<Long> = sendMessageRawTarget(token, chatId.toString(), text, keyboard)

    private fun sendMessageRawTarget(
        token: String,
        chatTarget: String,
        text: String,
        keyboard: List<List<TelegramInlineButton>>
    ): Result<Long> = runCatching {
        val payload = JsonObject().apply {
            addProperty("chat_id", chatTarget)
            addProperty("text", text)
            addProperty("parse_mode", "Markdown")
            addProperty("disable_web_page_preview", true)
            if (keyboard.isNotEmpty()) {
                add("reply_markup", buildReplyMarkupJson(keyboard))
            }
        }
        val req = Request.Builder()
            .url("$TG_API_BASE$token/sendMessage")
            .post(gson.toJson(payload).toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Telegram sendMessage HTTP ${resp.code}: ${extractDescription(body)}")
            val root = JsonParser.parseString(body).asJsonObject
            if (root.get("ok")?.asBoolean != true) error(extractDescription(body))
            root.getAsJsonObject("result")?.get("message_id")?.asLong ?: 0L
        }
    }

    private fun editMessage(
        token: String,
        chatId: Long,
        messageId: Long,
        text: String,
        keyboard: List<List<TelegramInlineButton>>
    ): Result<Unit> = runCatching {
        val payload = JsonObject().apply {
            addProperty("chat_id", chatId)
            addProperty("message_id", messageId)
            addProperty("text", text)
            addProperty("parse_mode", "Markdown")
            addProperty("disable_web_page_preview", true)
            if (keyboard.isNotEmpty()) {
                add("reply_markup", buildReplyMarkupJson(keyboard))
            }
        }
        val req = Request.Builder()
            .url("$TG_API_BASE$token/editMessageText")
            .post(gson.toJson(payload).toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Telegram editMessageText HTTP ${resp.code}")
        }
        Unit
    }

    private fun answerCallback(token: String, callbackQueryId: String) {
        runCatching {
            val payload = JsonObject().apply { addProperty("callback_query_id", callbackQueryId) }
            val req = Request.Builder()
                .url("$TG_API_BASE$token/answerCallbackQuery")
                .post(gson.toJson(payload).toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().close()
        }
    }

    private fun extractDescription(body: String): String = runCatching {
        JsonParser.parseString(body).asJsonObject.get("description")?.asString ?: body.take(120)
    }.getOrDefault(body.take(120))

    private fun escapeMarkdown(input: String): String = input
        .replace("_", "\\_")
        .replace("*", "\\*")
        .replace("`", "\\`")

    companion object {
        private const val TG_API_BASE = "https://api.telegram.org/bot"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        const val CB_GEN_KEY = "cb:gen_key"
        const val CB_RESET_PROMPT = "cb:reset_prompt"
        const val CB_RESET_PREFIX = "cb:reset:"
        const val CB_MY_STATUS = "cb:my_status"
        const val CB_USER_HOME = "cb:user_home"
        const val CB_ADMIN_HOME = "cb:admin_home"
        const val CB_ADM_TOGGLE_MAINT = "cb:adm_maint"
        const val CB_ADM_TOGGLE_RESET = "cb:adm_reset"
        const val CB_ADM_TOGGLE_VIP = "cb:adm_vip"
        const val CB_ADM_GEN_1D = "cb:adm_gen_1d"
        const val CB_ADM_GEN_7D = "cb:adm_gen_7d"
        const val CB_ADM_STATS = "cb:adm_stats"

        fun buildReplyMarkupJson(rows: List<List<TelegramInlineButton>>): JsonObject {
            val inlineKeyboard = JsonArray()
            rows.forEach { row ->
                val rowArr = JsonArray()
                row.forEach { btn ->
                    val btnObj = JsonObject().apply {
                        addProperty("text", btn.text)
                        if (!btn.url.isNullOrBlank()) {
                            addProperty("url", btn.url)
                        } else if (!btn.callbackData.isNullOrBlank()) {
                            addProperty("callback_data", btn.callbackData)
                        }
                    }
                    rowArr.add(btnObj)
                }
                inlineKeyboard.add(rowArr)
            }
            return JsonObject().apply { add("inline_keyboard", inlineKeyboard) }
        }
    }
}
