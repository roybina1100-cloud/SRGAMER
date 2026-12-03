package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppPreferences
import com.example.data.local.LicenseKeySummary
import com.example.data.local.LicenseManager
import com.example.data.local.LicenseValidationResult
import com.example.data.local.SandboxConfig
import com.example.data.local.SrDatabase
import com.example.data.remote.FirestoreRepository
import com.example.engine.ActiveSquadInfo
import com.example.engine.BotAccount
import com.example.engine.ClanGlorySummary
import com.example.engine.CommandProcessor
import com.example.engine.ConsoleLogLine
import com.example.engine.GarenaAccountEngine
import com.example.engine.GlorySnapshot
import com.example.engine.LogSeverity
import com.example.engine.ProxyManager
import com.example.engine.VaultModuleInfo
import com.example.engine.WorkspaceDataRepository
import com.example.engine.WorkspaceProvisioner
import com.example.engine.WorkspaceReport
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class HostRuntimeStatus {
    READY,
    RUNNING,
    STOPPED
}

enum class TermuxWizardStage {
    NONE,
    LAUNCH_MODE,
    SERVER_REGION,
    GUILD_ID,
    PROXY_MODE
}

data class WizardQuickOption(
    val inputValue: String,
    val label: String
)

data class MainUiState(
    val hostStatus: HostRuntimeStatus = HostRuntimeStatus.READY,
    val sandboxLabel: String = "Ready",
    val consoleLogs: List<ConsoleLogLine> = emptyList(),
    val commandInput: String = "",
    val wizardStage: TermuxWizardStage = TermuxWizardStage.NONE,
    val wizardOptions: List<WizardQuickOption> = emptyList(),
    val activeProxyLabel: String = "AUTO POOL",
    val activeLicense: LicenseKeySummary? = null,
    val currentDeviceId: String = "",
    val nowMs: Long = System.currentTimeMillis(),
    val sandboxConfig: SandboxConfig = SandboxConfig(),
    val workspaceReport: WorkspaceReport? = null,
    val vaultModules: List<VaultModuleInfo> = emptyList(),
    val adminFileStatusMessage: String? = null,
    val loadedAccounts: List<BotAccount> = emptyList(),
    val activeSquads: List<ActiveSquadInfo> = emptyList(),
    val clanHistory: List<ClanGlorySummary> = emptyList(),
    val glorySnapshot: GlorySnapshot = GlorySnapshot(718L, "Synced"),
    val allAdminKeys: List<LicenseKeySummary> = emptyList(),
    // Modal visibility
    val showLicenseDialog: Boolean = false,
    val licenseError: String? = null,
    val pendingStartAfterUnlock: Boolean = false,
    val showSettingsDialog: Boolean = false,
    val showAdminGateDialog: Boolean = false,
    val adminGateError: String? = null,
    val showAdminPanelDialog: Boolean = false,
    val showHudDialog: Boolean = false,
    val showMaintenanceDialog: Boolean = false
) {
    val isLicenseActive: Boolean
        get() = activeLicense != null && !activeLicense.isRevoked && !activeLicense.isExpired(nowMs)
}

class MainViewModel(
    application: Application,
    private val firestoreRepo: FirestoreRepository
) : ViewModel() {

    private val database = SrDatabase.getInstance(application)
    private val prefs = AppPreferences(application)
    private val licenseManager = LicenseManager(application, database.licenseDao(), prefs, firestoreRepo)
    private val provisioner = WorkspaceProvisioner(application)
    private val dataRepo = WorkspaceDataRepository(provisioner)
    private val proxyManager = ProxyManager()
    private val garenaEngine = GarenaAccountEngine(application, dataRepo, proxyManager)
    private val commandProcessor = CommandProcessor(provisioner, dataRepo)

    private val logSeq = AtomicLong(1L)
    private var botJob: Job? = null

    // Wizard selections
    private var wizardCount: Int = 8
    private var wizardExistingOnly: Boolean = false
    private var wizardRegion: String = "IND"
    private var wizardGuildId: String = "3057112074"
    private var wizardProxyMode: String = "AUTO"

    private val _uiState = MutableStateFlow(
        MainUiState(
            consoleLogs = listOf(
                ConsoleLogLine(
                    id = logSeq.getAndIncrement(),
                    text = "$ ready - tap START",
                    severity = LogSeverity.INFO
                )
            )
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        bootstrapWorkspaceAndState()
        startClockAndLicenseWatcher()
    }

    private fun bootstrapWorkspaceAndState() {
        viewModelScope.launch {
            val deviceId = licenseManager.getCurrentDeviceId()
            val report = provisioner.provisionWorkspace()
            val modules = provisioner.listVaultModules()
            val accounts = dataRepo.loadAccounts()
            val clans = dataRepo.loadClanHistory()
            val glory = dataRepo.loadGlorySnapshot()

            val cloudConfig = firestoreRepo.fetchUserConfig().getOrNull()
            if (cloudConfig != null) {
                prefs.saveSandboxConfig(cloudConfig)
            }

            _uiState.update {
                it.copy(
                    currentDeviceId = deviceId,
                    workspaceReport = report,
                    vaultModules = modules,
                    loadedAccounts = accounts,
                    clanHistory = clans,
                    glorySnapshot = glory,
                    sandboxLabel = if (report.missingFiles.isEmpty()) "Ready" else "Partial"
                )
            }

            // Pre-warm automatic proxy route so it stays connected automatically
            val cfg = prefs.sandboxConfigFlow.first()
            val prewarmedProxy = proxyManager.resolveWorkingProxy(cfg.proxyMode, cfg.customProxy)
            _uiState.update { it.copy(activeProxyLabel = prewarmedProxy.displayEndpoint) }

            if (report.missingFiles.isNotEmpty()) {
                appendLog(
                    "⚠️ Auto-setup notice: missing ${report.missingFiles.joinToString()}",
                    LogSeverity.WARNING
                )
            }
        }

        viewModelScope.launch {
            prefs.sandboxConfigFlow.collect { cfg ->
                _uiState.update { it.copy(sandboxConfig = cfg) }
            }
        }

        viewModelScope.launch {
            licenseManager.observeCloudLicenses().collect { cloudKeys ->
                if (cloudKeys.isNotEmpty()) {
                    licenseManager.cacheCloudKeysLocally(cloudKeys)
                }
            }
        }

        viewModelScope.launch {
            licenseManager.localKeysFlow.collect { keys ->
                _uiState.update { it.copy(allAdminKeys = keys) }
                val activeCode = _uiState.value.activeLicense?.keyCode
                if (activeCode != null) {
                    val refreshed = keys.firstOrNull { it.keyCode == activeCode }
                    if (refreshed == null || refreshed.isRevoked || refreshed.isExpired(System.currentTimeMillis())) {
                        handleLicenseInvalidated("License revoked, reset, or expired.")
                    } else {
                        _uiState.update { it.copy(activeLicense = refreshed) }
                    }
                }
            }
        }

        viewModelScope.launch {
            val savedKey = prefs.activeLicenseKeyFlow.first()
            if (!savedKey.isNullOrBlank()) {
                when (val result = licenseManager.checkExistingActiveKey(savedKey)) {
                    is LicenseValidationResult.Valid -> {
                        _uiState.update { it.copy(activeLicense = result.key) }
                    }
                    is LicenseValidationResult.Invalid -> {
                        prefs.setActiveLicenseKey(null)
                    }
                }
            }
        }
    }

    private fun startClockAndLicenseWatcher() {
        viewModelScope.launch {
            while (true) {
                delay(1000L)
                val now = System.currentTimeMillis()
                val currentActive = _uiState.value.activeLicense
                if (currentActive != null && (currentActive.isRevoked || currentActive.isExpired(now))) {
                    handleLicenseInvalidated("License timer expired — key remains saved until Admin deletes or resets it.")
                }
                _uiState.update { it.copy(nowMs = now) }
            }
        }
    }

    private suspend fun handleLicenseInvalidated(reason: String) {
        val wasRunning = botJob?.isActive == true
        botJob?.cancel()
        botJob = null
        prefs.setActiveLicenseKey(null)
        _uiState.update {
            it.copy(
                activeLicense = null,
                wizardStage = TermuxWizardStage.NONE,
                wizardOptions = emptyList(),
                hostStatus = if (wasRunning) HostRuntimeStatus.STOPPED else it.hostStatus,
                sandboxLabel = if (wasRunning) "Locked" else "Ready"
            )
        }
        if (wasRunning) {
            appendLog("🔒 $reason", LogSeverity.ERROR)
        }
    }

    fun appendLog(text: String, severity: LogSeverity = LogSeverity.INFO) {
        _uiState.update { state ->
            val updated = (state.consoleLogs + ConsoleLogLine(logSeq.getAndIncrement(), text, severity))
                .takeLast(380)
            state.copy(consoleLogs = updated)
        }
    }

    fun onCommandInputChange(value: String) {
        _uiState.update { it.copy(commandInput = value) }
    }

    fun onWizardOptionSelected(optionValue: String) {
        handleWizardResponse(optionValue)
    }

    fun submitCommand() {
        val cmd = _uiState.value.commandInput
        if (cmd.isBlank()) return
        _uiState.update { it.copy(commandInput = "") }

        if (_uiState.value.wizardStage != TermuxWizardStage.NONE) {
            handleWizardResponse(cmd.trim())
            return
        }

        viewModelScope.launch {
            commandProcessor.execute(
                rawCommand = cmd,
                config = _uiState.value.sandboxConfig,
                isUnlocked = _uiState.value.isLicenseActive,
                onLog = { line, sev -> appendLog(line, sev) },
                onStartRequested = { onStartClicked() },
                onStopRequested = { onStopClicked() },
                onRestartRequested = { onRestartClicked() },
                onClearConsole = { clearConsole() },
                onVerifyKey = { key -> verifyLicenseKey(key, startOnSuccess = false) }
            )
        }
    }

    fun onStartClicked() {
        val state = _uiState.value
        if (state.sandboxConfig.maintenanceEnabled) {
            botJob?.cancel()
            botJob = null
            _uiState.update { it.copy(showMaintenanceDialog = true, sandboxLabel = "Maintenance") }
            appendLog("🛠️ Maintenance Mode active — check Telegram channel for updates.", LogSeverity.WARNING)
            return
        }
        if (!state.isLicenseActive) {
            _uiState.update {
                it.copy(
                    showLicenseDialog = true,
                    licenseError = null,
                    pendingStartAfterUnlock = true
                )
            }
            appendLog("🔒 License verification required before START.", LogSeverity.WARNING)
            return
        }
        if (botJob?.isActive == true) {
            appendLog("⚡ Engine already running (${state.activeSquads.size} active squads).", LogSeverity.ACCENT)
            return
        }
        beginInteractiveTermuxWizard()
    }

    fun onStopClicked() {
        val wasRunning = botJob?.isActive == true
        botJob?.cancel()
        botJob = null
        _uiState.update {
            it.copy(
                hostStatus = HostRuntimeStatus.STOPPED,
                sandboxLabel = "Stopped",
                wizardStage = TermuxWizardStage.NONE,
                wizardOptions = emptyList()
            )
        }
        if (wasRunning) {
            appendLog("■ Session stopped by operator.", LogSeverity.ERROR)
        } else {
            appendLog("■ Engine idle — state set to Stopped.", LogSeverity.WARNING)
        }
    }

    fun onRestartClicked() {
        val state = _uiState.value
        if (state.sandboxConfig.maintenanceEnabled) {
            botJob?.cancel()
            botJob = null
            _uiState.update { it.copy(showMaintenanceDialog = true, sandboxLabel = "Maintenance") }
            appendLog("🛠️ Maintenance Mode active — check Telegram channel for updates.", LogSeverity.WARNING)
            return
        }
        if (!state.isLicenseActive) {
            _uiState.update {
                it.copy(
                    showLicenseDialog = true,
                    licenseError = null,
                    pendingStartAfterUnlock = true
                )
            }
            appendLog("🔒 License verification required before RESTART.", LogSeverity.WARNING)
            return
        }
        botJob?.cancel()
        botJob = null
        appendLog("↻ Restarting SR TermHost sandbox...", LogSeverity.ACCENT)
        beginInteractiveTermuxWizard()
    }

    private fun beginInteractiveTermuxWizard() {
        val existingCount = _uiState.value.loadedAccounts.size.coerceAtLeast(25)
        appendLog("┏━━ 01 · LAUNCH MODE ━━━━━━━━━━━━━━━━━━━━━━━━━━━━┓", LogSeverity.ACCENT)
        appendLog("┃ ◆ 1  Create 4 Verified Accounts   (1 BR Squad) ┃", LogSeverity.SUCCESS)
        appendLog("┃ ◆ 2  Create 8 Verified Accounts   (2 BR Squads)┃", LogSeverity.INFO)
        appendLog("┃ ◆ 3  Skip & Load Existing accounts.json ($existingCount) ┃", LogSeverity.WARNING)
        appendLog("┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛", LogSeverity.ACCENT)
        appendLog("┌─[SR24]─▸ Select option (1 / 2 / 3) :", LogSeverity.COMMAND)

        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.LAUNCH_MODE,
                wizardOptions = listOf(
                    WizardQuickOption("1", "1 • 4 Accounts"),
                    WizardQuickOption("2", "2 • 8 Accounts"),
                    WizardQuickOption("3", "3 • Load Existing")
                ),
                sandboxLabel = "Setup"
            )
        }
    }

    private fun handleWizardResponse(input: String) {
        val stage = _uiState.value.wizardStage
        appendLog("▸ $input", LogSeverity.COMMAND)

        when (stage) {
            TermuxWizardStage.LAUNCH_MODE -> {
                when (input.trim()) {
                    "1" -> {
                        wizardCount = 4
                        wizardExistingOnly = false
                        showRegionPrompt()
                    }
                    "2" -> {
                        wizardCount = 8
                        wizardExistingOnly = false
                        showRegionPrompt()
                    }
                    "3" -> {
                        wizardCount = _uiState.value.loadedAccounts.size.coerceAtLeast(8).coerceAtMost(25)
                        wizardExistingOnly = true
                        wizardRegion = _uiState.value.sandboxConfig.region
                        showGuildPrompt()
                    }
                    else -> {
                        appendLog("▲ Invalid choice! Enter 1, 2, or 3.", LogSeverity.WARNING)
                    }
                }
            }
            TermuxWizardStage.SERVER_REGION -> {
                when (input.trim()) {
                    "1", "BD", "bd" -> {
                        wizardRegion = "BD"
                        showGuildPrompt()
                    }
                    "2", "IND", "ind", "IN", "in" -> {
                        wizardRegion = "IND"
                        showGuildPrompt()
                    }
                    else -> appendLog("▲ Please enter 1 (BD) or 2 (IND).", LogSeverity.WARNING)
                }
            }
            TermuxWizardStage.GUILD_ID -> {
                val cleaned = input.trim()
                if (cleaned == "0" || cleaned.equals("skip", ignoreCase = true) || cleaned.all { it.isDigit() }) {
                    wizardGuildId = if (cleaned.equals("skip", ignoreCase = true)) "0" else cleaned
                    showProxyPrompt()
                } else {
                    appendLog("▲ Guild ID must contain numbers only (or 0 to skip).", LogSeverity.WARNING)
                }
            }
            TermuxWizardStage.PROXY_MODE -> {
                when (input.trim()) {
                    "1", "AUTO", "auto" -> {
                        wizardProxyMode = "AUTO"
                        finishWizardAndRun()
                    }
                    "2", "DIRECT", "direct" -> {
                        wizardProxyMode = "DIRECT"
                        finishWizardAndRun()
                    }
                    else -> {
                        // Allow entering host:port directly as custom proxy
                        if (proxyManager.parseCustomProxy(input) != null) {
                            wizardProxyMode = "CUSTOM"
                            viewModelScope.launch {
                                val updated = _uiState.value.sandboxConfig.copy(
                                    proxyMode = "CUSTOM",
                                    customProxy = input.trim()
                                )
                                prefs.saveSandboxConfig(updated)
                                finishWizardAndRun(customProxyOverride = input.trim())
                            }
                        } else {
                            appendLog("▲ Choose 1 (Auto Proxy), 2 (Direct), or type host:port.", LogSeverity.WARNING)
                        }
                    }
                }
            }
            TermuxWizardStage.NONE -> Unit
        }
    }

    private fun showRegionPrompt() {
        appendLog("┏━━ 02 · SERVER REGION ━━━━━━━━━━━━━━━━━━━━━━━━━━┓", LogSeverity.ACCENT)
        appendLog("┃ ◆ 1  Bangladesh   ▸ BD Server                  ┃", LogSeverity.SUCCESS)
        appendLog("┃ ◆ 2  India        ▸ IND Server                 ┃", LogSeverity.INFO)
        appendLog("┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛", LogSeverity.ACCENT)
        appendLog("┌─[SR24]─▸ Choose Server (1 / 2) :", LogSeverity.COMMAND)

        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.SERVER_REGION,
                wizardOptions = listOf(
                    WizardQuickOption("1", "1 • BD Server"),
                    WizardQuickOption("2", "2 • IND Server")
                )
            )
        }
    }

    private fun showGuildPrompt() {
        val defaultGuild = _uiState.value.sandboxConfig.guildId.ifBlank { "3057112074" }
        appendLog("┏━━ 03 · GUILD AUTO-JOIN ━━━━━━━━━━━━━━━━━━━━━━━━┓", LogSeverity.ACCENT)
        appendLog("┃ Enter numeric Guild ID or enter 0 to skip.     ┃", LogSeverity.INFO)
        appendLog("┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛", LogSeverity.ACCENT)
        appendLog("┌─[SR24]─▸ Guild ID (0 to skip) :", LogSeverity.COMMAND)

        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.GUILD_ID,
                wizardOptions = listOf(
                    WizardQuickOption(defaultGuild, "Join $defaultGuild"),
                    WizardQuickOption("0", "0 • Skip")
                )
            )
        }
    }

    private fun showProxyPrompt() {
        val custom = _uiState.value.sandboxConfig.customProxy
        appendLog("┏━━ 04 · PROXY ROUTING ━━━━━━━━━━━━━━━━━━━━━━━━━━┓", LogSeverity.ACCENT)
        appendLog("┃ ◆ 1  Auto Proxy Pool + Direct Failover (Fast)  ┃", LogSeverity.SUCCESS)
        appendLog("┃ ◆ 2  Direct Connection                         ┃", LogSeverity.INFO)
        if (custom.isNotBlank()) {
            appendLog("┃ ◆ Type $custom for Saved Custom Proxy          ┃", LogSeverity.WARNING)
        }
        appendLog("┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛", LogSeverity.ACCENT)
        appendLog("┌─[SR24]─▸ Proxy Mode (1 / 2 or host:port) :", LogSeverity.COMMAND)

        val options = buildList {
            add(WizardQuickOption("1", "1 • Auto Proxy"))
            if (custom.isNotBlank()) {
                add(WizardQuickOption(custom, "Custom ($custom)"))
            }
            add(WizardQuickOption("2", "2 • Direct"))
        }

        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.PROXY_MODE,
                wizardOptions = options
            )
        }
    }

    private fun finishWizardAndRun(customProxyOverride: String? = null) {
        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.NONE,
                wizardOptions = emptyList()
            )
        }
        val cfg = _uiState.value.sandboxConfig
        val resolvedCustom = customProxyOverride ?: cfg.customProxy
        viewModelScope.launch {
            val updatedCfg = cfg.copy(
                region = wizardRegion,
                botCount = wizardCount,
                guildId = wizardGuildId,
                proxyMode = wizardProxyMode,
                customProxy = resolvedCustom
            )
            prefs.saveSandboxConfig(updatedCfg)
            firestoreRepo.saveUserConfig(updatedCfg)
        }
        launchBotExecution(
            region = wizardRegion,
            botCount = wizardCount,
            guildId = wizardGuildId,
            existingOnly = wizardExistingOnly,
            proxyMode = wizardProxyMode,
            customProxy = resolvedCustom,
            autoFallback = cfg.autoFallback
        )
    }

    private fun clearConsole() {
        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.NONE,
                wizardOptions = emptyList(),
                consoleLogs = listOf(
                    ConsoleLogLine(logSeq.getAndIncrement(), "$ ready - tap START", LogSeverity.INFO)
                )
            )
        }
    }

    private fun launchBotExecution(
        region: String,
        botCount: Int,
        guildId: String,
        existingOnly: Boolean,
        proxyMode: String,
        customProxy: String,
        autoFallback: Boolean
    ) {
        botJob?.cancel()
        botJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    hostStatus = HostRuntimeStatus.RUNNING,
                    sandboxLabel = "Active"
                )
            }
            val report = provisioner.provisionWorkspace()
            val modules = provisioner.listVaultModules()
            val modifiedCount = modules.count { it.isModified }
            _uiState.update { it.copy(workspaceReport = report, vaultModules = modules) }
            appendLog(
                "📦 [AUTO-SETUP] Loaded ${report.installedFiles.size} vault modules & ${report.requirements.size} dependencies",
                LogSeverity.SUCCESS
            )
            if (modifiedCount > 0) {
                appendLog("📂 Applying $modifiedCount Admin-updated module(s) from vault", LogSeverity.ACCENT)
            }

            try {
                garenaEngine.runAutomationSession(
                    region = region,
                    requestedCount = botCount,
                    guildId = guildId,
                    useExistingOnly = existingOnly,
                    proxyMode = proxyMode,
                    customProxy = customProxy,
                    autoFallback = autoFallback,
                    onLog = { line, sev -> appendLog(line, sev) },
                    onProxyStatus = { proxyLabel ->
                        _uiState.update { it.copy(activeProxyLabel = proxyLabel) }
                    },
                    onSquadsUpdated = { squads ->
                        _uiState.update { it.copy(activeSquads = squads) }
                    },
                    onGloryEarned = { delta ->
                        viewModelScope.launch {
                            val ts = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())
                            val updatedGlory = dataRepo.incrementGlory(delta, ts)
                            val refreshedAccounts = dataRepo.loadAccounts()
                            _uiState.update {
                                it.copy(
                                    glorySnapshot = updatedGlory,
                                    loadedAccounts = refreshedAccounts
                                )
                            }
                        }
                    }
                )
            } finally {
                if (_uiState.value.hostStatus == HostRuntimeStatus.RUNNING && botJob?.isCancelled != true) {
                    _uiState.update {
                        it.copy(
                            hostStatus = HostRuntimeStatus.STOPPED,
                            sandboxLabel = "Idle"
                        )
                    }
                }
            }
        }
    }

    fun openLicenseDialog() {
        _uiState.update {
            it.copy(
                showLicenseDialog = true,
                licenseError = null,
                pendingStartAfterUnlock = false
            )
        }
    }

    fun dismissLicenseDialog() {
        _uiState.update {
            it.copy(
                showLicenseDialog = false,
                licenseError = null,
                pendingStartAfterUnlock = false
            )
        }
    }

    fun verifyLicenseKey(rawKey: String, startOnSuccess: Boolean = _uiState.value.pendingStartAfterUnlock) {
        viewModelScope.launch {
            when (val result = licenseManager.verifyAndActivateKey(rawKey)) {
                is LicenseValidationResult.Valid -> {
                    _uiState.update {
                        it.copy(
                            activeLicense = result.key,
                            showLicenseDialog = false,
                            licenseError = null,
                            pendingStartAfterUnlock = false
                        )
                    }
                    val rem = LicenseManager.formatCountdown(result.key.remainingMs(System.currentTimeMillis()))
                    appendLog(
                        "🔑 License verified (${result.key.boundDevices.size}/${result.key.maxDevices} devices • $rem remaining)",
                        LogSeverity.SUCCESS
                    )
                    if (startOnSuccess) {
                        beginInteractiveTermuxWizard()
                    }
                }
                is LicenseValidationResult.Invalid -> {
                    _uiState.update { it.copy(licenseError = result.reason) }
                    appendLog("✖ License rejected: ${result.reason}", LogSeverity.ERROR)
                }
            }
        }
    }

    fun lockActiveSession() {
        viewModelScope.launch {
            botJob?.cancel()
            botJob = null
            licenseManager.deactivateSession()
            _uiState.update {
                it.copy(
                    activeLicense = null,
                    hostStatus = HostRuntimeStatus.READY,
                    sandboxLabel = "Ready",
                    wizardStage = TermuxWizardStage.NONE,
                    wizardOptions = emptyList(),
                    showLicenseDialog = false
                )
            }
            appendLog("🔒 Session locked. Key preserved until Admin deletes or resets it.", LogSeverity.WARNING)
        }
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettingsDialog = true) }
    }

    fun dismissSettings() {
        _uiState.update { it.copy(showSettingsDialog = false) }
    }

    fun saveSandboxConfig(config: SandboxConfig) {
        viewModelScope.launch {
            prefs.saveSandboxConfig(config)
            firestoreRepo.saveUserConfig(config)
            _uiState.update { it.copy(showSettingsDialog = false) }
            appendLog(
                "⚙ Config saved: Region=${config.region} • Bots=${config.botCount} • Proxy=${config.proxyMode}",
                LogSeverity.ACCENT
            )
        }
    }

    fun openAdminGate() {
        _uiState.update {
            it.copy(
                showSettingsDialog = false,
                showAdminGateDialog = true,
                adminGateError = null
            )
        }
    }

    fun dismissAdminGate() {
        _uiState.update { it.copy(showAdminGateDialog = false, adminGateError = null) }
    }

    fun submitAdminKey(input: String) {
        if (licenseManager.isValidAdminAuthorization(input)) {
            _uiState.update {
                it.copy(
                    showAdminGateDialog = false,
                    adminGateError = null,
                    showAdminPanelDialog = true
                )
            }
        } else {
            _uiState.update { it.copy(adminGateError = "Invalid authorization key.") }
        }
    }

    fun dismissAdminPanel() {
        _uiState.update { it.copy(showAdminPanelDialog = false) }
    }

    fun generateAdminLicenseKey(maxDevices: Int, durationMinutes: Long, note: String) {
        viewModelScope.launch {
            val res = licenseManager.createLicenseKey(
                maxDevices = maxDevices.coerceAtLeast(1),
                durationMinutes = durationMinutes.coerceAtLeast(1L),
                note = note
            )
            res.onSuccess { created ->
                appendLog("🗝️ License key generated: ${created.keyCode}", LogSeverity.SUCCESS)
            }
        }
    }

    fun resetAdminKey(keyCode: String) {
        viewModelScope.launch {
            licenseManager.resetKey(keyCode)
            appendLog("🔄 Key $keyCode reset (device slots & timer cleared).", LogSeverity.ACCENT)
        }
    }

    fun toggleRevokeKey(keyCode: String, revoked: Boolean) {
        viewModelScope.launch {
            licenseManager.toggleRevoke(keyCode, revoked)
        }
    }

    fun deleteAdminKey(keyCode: String) {
        viewModelScope.launch {
            licenseManager.deleteKey(keyCode)
        }
    }

    fun importAdminSingleFile(uri: Uri) {
        viewModelScope.launch {
            val res = provisioner.importSingleUri(uri)
            res.onSuccess { result ->
                refreshVaultAfterAdminChange(
                    "Imported & encrypted ${result.extractedFiles.size} file(s): ${result.extractedFiles.joinToString()}"
                )
            }.onFailure { err ->
                _uiState.update {
                    it.copy(adminFileStatusMessage = "Upload failed: ${err.localizedMessage ?: "Invalid file"}")
                }
            }
        }
    }

    fun importAdminZipArchive(uri: Uri) {
        viewModelScope.launch {
            val res = provisioner.importZipUri(uri)
            res.onSuccess { result ->
                val skippedText = if (result.skippedFiles.isNotEmpty()) {
                    " (skipped ${result.skippedFiles.size})"
                } else {
                    ""
                }
                refreshVaultAfterAdminChange(
                    "Extracted & encrypted ${result.extractedFiles.size} file(s)$skippedText — ready to run"
                )
            }.onFailure { err ->
                _uiState.update {
                    it.copy(adminFileStatusMessage = "ZIP extract failed: ${err.localizedMessage ?: "Invalid archive"}")
                }
            }
        }
    }

    fun readAdminModuleCode(fileName: String): String {
        return provisioner.readWorkspaceFile(fileName).orEmpty()
    }

    fun saveAdminModuleCode(fileName: String, content: String) {
        viewModelScope.launch {
            val ok = provisioner.writeWorkspaceFile(fileName, content, markModified = true)
            if (ok) {
                refreshVaultAfterAdminChange("Saved & encrypted $fileName in vault")
            } else {
                _uiState.update { it.copy(adminFileStatusMessage = "Failed to save $fileName") }
            }
        }
    }

    fun restoreDefaultVaultFiles() {
        viewModelScope.launch {
            val report = provisioner.restoreDefaultBundledFiles()
            val modules = provisioner.listVaultModules()
            val accounts = dataRepo.loadAccounts()
            val clans = dataRepo.loadClanHistory()
            val glory = dataRepo.loadGlorySnapshot()
            _uiState.update {
                it.copy(
                    workspaceReport = report,
                    vaultModules = modules,
                    loadedAccounts = accounts,
                    clanHistory = clans,
                    glorySnapshot = glory,
                    adminFileStatusMessage = "Restored ${report.installedFiles.size} default encrypted modules"
                )
            }
            appendLog("🔄 Vault restored to ${report.installedFiles.size} default encrypted modules", LogSeverity.ACCENT)
        }
    }

    private suspend fun refreshVaultAfterAdminChange(statusMessage: String) {
        val report = provisioner.provisionWorkspace()
        val modules = provisioner.listVaultModules()
        val accounts = dataRepo.loadAccounts()
        val clans = dataRepo.loadClanHistory()
        val glory = dataRepo.loadGlorySnapshot()
        _uiState.update {
            it.copy(
                workspaceReport = report,
                vaultModules = modules,
                loadedAccounts = accounts,
                clanHistory = clans,
                glorySnapshot = glory,
                adminFileStatusMessage = statusMessage
            )
        }
        appendLog("📂 [VAULT UPDATE] $statusMessage", LogSeverity.SUCCESS)
    }

    fun saveMaintenanceSettings(enabled: Boolean, telegramUrl: String, message: String) {
        viewModelScope.launch {
            val current = _uiState.value.sandboxConfig
            val updated = current.copy(
                maintenanceEnabled = enabled,
                telegramChannelUrl = telegramUrl.trim(),
                maintenanceMessage = message.trim().ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE }
            )
            prefs.saveSandboxConfig(updated)
            firestoreRepo.saveUserConfig(updated)
            if (enabled) {
                botJob?.cancel()
                botJob = null
            }
            _uiState.update {
                it.copy(
                    sandboxLabel = if (enabled) "Maintenance" else "Ready",
                    adminFileStatusMessage = if (enabled) "Maintenance Mode ON" else "Maintenance Mode OFF"
                )
            }
            appendLog(
                if (enabled) "🛠️ Maintenance Mode enabled by Admin." else "✅ Maintenance Mode disabled by Admin.",
                if (enabled) LogSeverity.WARNING else LogSeverity.SUCCESS
            )
        }
    }

    fun dismissMaintenanceDialog() {
        _uiState.update { it.copy(showMaintenanceDialog = false) }
    }

    fun openHud() {
        viewModelScope.launch {
            val accounts = dataRepo.loadAccounts()
            val clans = dataRepo.loadClanHistory()
            val glory = dataRepo.loadGlorySnapshot()
            _uiState.update {
                it.copy(
                    loadedAccounts = accounts,
                    clanHistory = clans,
                    glorySnapshot = glory,
                    showHudDialog = true
                )
            }
        }
    }

    fun dismissHud() {
        _uiState.update { it.copy(showHudDialog = false) }
    }
}
