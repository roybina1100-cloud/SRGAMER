package com.example.service

import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.data.local.SandboxConfig
import com.example.engine.ActiveSquadInfo
import com.example.engine.ConsoleLogLine
import com.example.engine.GarenaAccountEngine
import com.example.engine.LogSeverity
import com.example.engine.ProxyManager
import com.example.engine.VaultScriptRuntime
import com.example.engine.WorkspaceDataRepository
import com.example.engine.WorkspaceProvisioner
import com.example.viewmodel.HostRuntimeStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class RuntimeEngineSnapshot(
    val hostStatus: HostRuntimeStatus = HostRuntimeStatus.READY,
    val sandboxLabel: String = "Ready",
    val activeSquads: List<ActiveSquadInfo> = emptyList(),
    val isRunning: Boolean = false
)

/**
 * Process-scoped engine runtime controller shared between BotRunnerService and MainViewModel.
 * Keeps TCP/UDP/HTTP automation alive continuously in the background until explicitly stopped.
 */
object EngineRuntimeController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val logSeq = AtomicLong(1L)

    @Volatile private var botJob: Job? = null
    @Volatile private var tgBotJob: Job? = null

    private val _snapshot = MutableStateFlow(RuntimeEngineSnapshot())
    val snapshot: StateFlow<RuntimeEngineSnapshot> = _snapshot.asStateFlow()

    private val _tgFailoverStatus = MutableStateFlow("BOT STOPPED")
    val tgFailoverStatus: StateFlow<String> = _tgFailoverStatus.asStateFlow()

    private val _tgBotRunning = MutableStateFlow(false)
    val tgBotRunning: StateFlow<Boolean> = _tgBotRunning.asStateFlow()

    private val _logs = MutableStateFlow(
        listOf(
            ConsoleLogLine(
                id = logSeq.getAndIncrement(),
                text = "$ ready - tap START",
                severity = LogSeverity.INFO
            )
        )
    )
    val logs: StateFlow<List<ConsoleLogLine>> = _logs.asStateFlow()

    private val _dataUpdatedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val dataUpdatedEvents: SharedFlow<Unit> = _dataUpdatedEvents.asSharedFlow()

    fun appendLog(text: String, severity: LogSeverity = LogSeverity.INFO) {
        _logs.update { current ->
            (current + ConsoleLogLine(logSeq.getAndIncrement(), text, severity)).takeLast(400)
        }
    }

    fun clearLogs() {
        _logs.value = listOf(
            ConsoleLogLine(
                id = logSeq.getAndIncrement(),
                text = "$ ready - tap START",
                severity = LogSeverity.INFO
            )
        )
    }

    fun setIdleLabel(status: HostRuntimeStatus, label: String) {
        _snapshot.update { it.copy(hostStatus = status, sandboxLabel = label) }
    }

    fun isRunning(): Boolean = botJob?.isActive == true

    fun isTelegramBotRunning(): Boolean = tgBotJob?.isActive == true

    fun startTelegramBotLoop(
        context: Context,
        shieldId: String,
        botEngine: com.example.engine.TelegramBotEngine,
        policyProvider: () -> com.example.data.remote.AdminControlPolicy,
        onPolicyMutated: suspend (com.example.data.remote.AdminControlPolicy) -> Unit
    ) {
        val appContext = context.applicationContext
        if (tgBotJob?.isActive == true) return
        _tgBotRunning.value = true
        val initialPolicy = policyProvider()
        val label = initialPolicy.telegramBotUsername.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "TG Bot"
        BotRunnerService.startOrUpdate(
            appContext,
            statusText = if (isRunning()) "Automation + $label active in background" else "$label polling 24/7 in background"
        )
        tgBotJob = scope.launch {
            try {
                botEngine.runBotPollingLoop(
                    shieldId = shieldId,
                    policyProvider = policyProvider,
                    onPolicyMutated = onPolicyMutated,
                    onFailoverStatus = { status -> _tgFailoverStatus.value = status },
                    onLog = ::appendLog
                )
            } finally {
                _tgBotRunning.value = false
                if (!isRunning()) {
                    BotRunnerService.stopService(appContext)
                }
            }
        }
    }

    fun stopTelegramBotLoop(context: Context) {
        val appContext = context.applicationContext
        tgBotJob?.cancel()
        tgBotJob = null
        _tgBotRunning.value = false
        _tgFailoverStatus.value = "BOT STOPPED"
        if (!isRunning()) {
            BotRunnerService.stopService(appContext)
        }
    }

    @Synchronized
    fun startAutomation(
        context: Context,
        region: String,
        botCount: Int,
        guildId: String,
        existingOnly: Boolean,
        autoFallback: Boolean,
        targetScriptName: String? = null,
        bypassEnabled: Boolean = true,
        extraAiPackages: List<String> = emptyList()
    ) {
        val appContext = context.applicationContext
        botJob?.cancel()
        botJob = scope.launch {
            _snapshot.update {
                it.copy(
                    hostStatus = HostRuntimeStatus.RUNNING,
                    sandboxLabel = "Active (BG)",
                    isRunning = true
                )
            }
            BotRunnerService.startOrUpdate(
                appContext,
                statusText = "Running $botCount bots ($region) • Background Active"
            )

            try {
                appendLog("🔓 [DECRYPT START] Unlocking encrypted runtime workspace...", LogSeverity.ACCENT)
                val provisioner = WorkspaceProvisioner(appContext)
                val dataRepo = WorkspaceDataRepository(provisioner)
                val proxyManager = ProxyManager()
                val garenaEngine = GarenaAccountEngine(appContext, provisioner, dataRepo, proxyManager)

                var report = VaultScriptRuntime.ensureRequirementsInstalledFirst(
                    provisioner = provisioner,
                    extraPackages = extraAiPackages,
                    onLog = ::appendLog
                )
                var modules = provisioner.listVaultModules()
                if (modules.none { it.fileName.endsWith(".py", ignoreCase = true) }) {
                    appendLog("🔧 [SELF-HEAL] Re-provisioning missing encrypted modules before decryption...", LogSeverity.WARNING)
                    provisioner.restoreDefaultBundledFiles()
                    report = VaultScriptRuntime.ensureRequirementsInstalledFirst(
                        provisioner = provisioner,
                        extraPackages = extraAiPackages,
                        onLog = ::appendLog
                    )
                    modules = provisioner.listVaultModules()
                }
                val modifiedCount = modules.count { it.isModified }

                appendLog(
                    "🔓 [STEP 2 • DECRYPT] Decrypting ${report.installedFiles.size} encrypted vault module(s) in memory (${report.requirements.size} deps active)...",
                    LogSeverity.SUCCESS
                )
                if (modifiedCount > 0) {
                    appendLog(
                        "📂 Applying $modifiedCount Admin-uploaded/edited module(s) from encrypted storage",
                        LogSeverity.ACCENT
                    )
                }

                val startupConfig = SandboxConfig(
                    region = region,
                    botCount = botCount,
                    guildId = guildId,
                    autoFallback = autoFallback,
                    bypassEnabled = bypassEnabled
                )

                val effectiveOverrides = VaultScriptRuntime.executeAutomationStartupChain(
                    provisioner = provisioner,
                    httpClient = proxyManager.buildDirectHttpClient(),
                    garenaEngine = garenaEngine,
                    config = startupConfig,
                    entryScriptName = targetScriptName ?: "main.py",
                    onLog = ::appendLog
                )
                appendLog("▶ [STEP 3 • EXECUTE] Decrypted runtime overrides armed — starting live automation...", LogSeverity.ACCENT)

                garenaEngine.runAutomationSession(
                    region = region,
                    requestedCount = botCount,
                    guildId = guildId,
                    useExistingOnly = existingOnly,
                    autoFallback = autoFallback,
                    overrides = effectiveOverrides,
                    onLog = ::appendLog,
                    onSquadsUpdated = { squads ->
                        _snapshot.update { it.copy(activeSquads = squads) }
                        val liveCount = squads.sumOf { it.members.size }
                        BotRunnerService.startOrUpdate(
                            appContext,
                            statusText = "${squads.size} squad(s) • $liveCount bots active ($region)"
                        )
                    },
                    onGloryEarned = { delta ->
                        scope.launch {
                            val ts = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())
                            if (delta > 0L) {
                                dataRepo.incrementGlory(delta, ts)
                            }
                            _dataUpdatedEvents.tryEmit(Unit)
                        }
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("✖ Runtime error: ${e.localizedMessage ?: "Session interrupted"}", LogSeverity.ERROR)
            } finally {
                val activeSnapshot = _snapshot.value
                if (activeSnapshot.isRunning && botJob?.isCancelled != true) {
                    _snapshot.update {
                        it.copy(
                            hostStatus = HostRuntimeStatus.STOPPED,
                            sandboxLabel = "Idle",
                            isRunning = false
                        )
                    }
                    if (!isTelegramBotRunning()) {
                        BotRunnerService.stopService(appContext)
                    }
                }
            }
        }
    }

    @Synchronized
    fun stopAutomation(
        context: Context,
        status: HostRuntimeStatus = HostRuntimeStatus.STOPPED,
        label: String = "Stopped",
        logMessage: String? = null,
        logSeverity: LogSeverity = LogSeverity.WARNING
    ) {
        val wasRunning = botJob?.isActive == true
        botJob?.cancel()
        botJob = null
        _snapshot.update {
            it.copy(
                hostStatus = status,
                sandboxLabel = label,
                isRunning = false
            )
        }
        if (!isTelegramBotRunning()) {
            BotRunnerService.stopService(context.applicationContext)
        } else {
            BotRunnerService.startOrUpdate(context.applicationContext, "Telegram Bot polling 24/7 in background")
        }
        if (!logMessage.isNullOrBlank()) {
            appendLog(logMessage, logSeverity)
        } else if (wasRunning) {
            appendLog("■ Session stopped by operator.", LogSeverity.ERROR)
        } else {
            appendLog("■ Engine idle — state set to $label.", LogSeverity.WARNING)
        }
    }

    fun runStandaloneVaultScript(
        context: Context,
        fileName: String,
        config: SandboxConfig
    ) {
        val appContext = context.applicationContext
        scope.launch {
            try {
                appendLog("🔓 [DECRYPT START] Initializing '$fileName' & requirements check...", LogSeverity.ACCENT)
                val provisioner = WorkspaceProvisioner(appContext)
                val dataRepo = WorkspaceDataRepository(provisioner)
                val proxyManager = ProxyManager()
                val garenaEngine = GarenaAccountEngine(appContext, provisioner, dataRepo, proxyManager)
                val isGeneratorOnly = fileName.trim().equals("guest_generator.py", ignoreCase = true)

                VaultScriptRuntime.ensureRequirementsInstalledFirst(
                    provisioner = provisioner,
                    extraPackages = emptyList(),
                    onLog = ::appendLog
                )

                val ran = VaultScriptRuntime.executeVaultModule(
                    provisioner = provisioner,
                    fileName = fileName,
                    httpClient = proxyManager.buildDirectHttpClient(),
                    garenaEngine = garenaEngine,
                    config = config,
                    onLog = ::appendLog,
                    executeGuestBatchInChain = isGeneratorOnly,
                    executeHomorNetworkSync = !isGeneratorOnly
                )
                if (!ran) {
                    appendLog("⚠️ Module $fileName not found in encrypted vault.", LogSeverity.WARNING)
                } else {
                    _dataUpdatedEvents.tryEmit(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("✖ Module execution error ($fileName): ${e.localizedMessage ?: "Failed"}", LogSeverity.ERROR)
            }
        }
    }
}
