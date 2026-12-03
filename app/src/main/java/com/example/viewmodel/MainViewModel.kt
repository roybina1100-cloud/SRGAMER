package com.example.viewmodel

import android.content.Context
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
import com.example.engine.GlorySnapshot
import com.example.engine.LogSeverity
import com.example.engine.ProxyManager
import com.example.engine.VaultModuleInfo
import com.example.engine.WorkspaceDataRepository
import com.example.engine.WorkspaceProvisioner
import com.example.engine.WorkspaceReport
import com.example.service.EngineRuntimeController
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    private val appContext: Context,
    private val firestoreRepo: FirestoreRepository,
    initialUserId: String? = null
) : ViewModel() {

    private val database = SrDatabase.getInstance(appContext)
    private val prefs = AppPreferences(appContext)
    private val licenseManager = LicenseManager(appContext, database.licenseDao(), prefs, firestoreRepo)
    private val provisioner = WorkspaceProvisioner(appContext)
    private val dataRepo = WorkspaceDataRepository(provisioner)
    private val proxyManager = ProxyManager()
    private val commandProcessor = CommandProcessor(provisioner, dataRepo)
    @Volatile private var currentAuthUid: String? = initialUserId?.takeIf { it.isNotBlank() }
    @Volatile private var didInitialCloudBackfill = false

    // Wizard selections
    private var wizardCount: Int = 8
    private var wizardExistingOnly: Boolean = false
    private var wizardRegion: String = "IND"
    private var wizardGuildId: String = "3057112074"
    private var wizardProxyMode: String = "AUTO"
    private var wizardTargetScript: String? = null

    private val _uiState = MutableStateFlow(
        MainUiState(
            consoleLogs = EngineRuntimeController.logs.value
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        observeEngineRuntime()
        bootstrapWorkspaceAndState()
        startClockAndLicenseWatcher()
    }

    private fun observeEngineRuntime() {
        viewModelScope.launch {
            EngineRuntimeController.logs.collect { logs ->
                _uiState.update { it.copy(consoleLogs = logs) }
            }
        }
        viewModelScope.launch {
            EngineRuntimeController.snapshot.collect { snap ->
                _uiState.update { state ->
                    val shouldSyncLabel = snap.isRunning ||
                        (state.wizardStage == TermuxWizardStage.NONE &&
                            !state.sandboxConfig.maintenanceEnabled &&
                            state.sandboxLabel != "Locked")
                    state.copy(
                        hostStatus = snap.hostStatus,
                        sandboxLabel = if (shouldSyncLabel) snap.sandboxLabel else state.sandboxLabel,
                        activeProxyLabel = snap.activeProxyLabel,
                        activeSquads = snap.activeSquads
                    )
                }
            }
        }
        viewModelScope.launch {
            EngineRuntimeController.dataUpdatedEvents.collect {
                val accounts = dataRepo.loadAccounts()
                val glory = dataRepo.loadGlorySnapshot()
                val clans = dataRepo.loadClanHistory()
                _uiState.update {
                    it.copy(
                        loadedAccounts = accounts,
                        glorySnapshot = glory,
                        clanHistory = clans
                    )
                }
            }
        }
    }

    private fun bootstrapWorkspaceAndState() {
        viewModelScope.launch {
            val deviceId = licenseManager.getCurrentDeviceId()
            val report = provisioner.provisionWorkspace()
            val modules = provisioner.listVaultModules()
            val accounts = dataRepo.loadAccounts()
            val clans = dataRepo.loadClanHistory()
            val glory = dataRepo.loadGlorySnapshot()

            if (currentAuthUid != null) {
                val cloudConfig = firestoreRepo.fetchUserConfig().getOrNull()
                if (cloudConfig != null) {
                    prefs.saveSandboxConfig(cloudConfig)
                }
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
            val vaultProxies = com.example.engine.VaultScriptRuntime.parseVaultOverrides(provisioner).customProxies
            val prewarmedProxy = proxyManager.resolveWorkingProxy(cfg.proxyMode, cfg.customProxy, vaultProxies)
            EngineRuntimeController.updateProxyLabel(prewarmedProxy.displayEndpoint)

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
            licenseManager.observeCloudLicenses()
                .catch { e ->
                    if (e is CancellationException) throw e
                    val fsEx = generateSequence<Throwable>(e) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    val reason = fsEx?.message ?: e.localizedMessage ?: "Cloud sync unavailable"
                    if (currentAuthUid != null) {
                        appendLog("⚠️ Firebase license sync warning: $reason", LogSeverity.WARNING)
                    }
                }
                .collect { cloudKeys ->
                    val activeUid = currentAuthUid
                    if (activeUid == null) {
                        return@collect
                    }
                    if (cloudKeys.isNotEmpty()) {
                        licenseManager.cacheCloudKeysLocally(cloudKeys)
                    }
                    if (!didInitialCloudBackfill) {
                        didInitialCloudBackfill = true
                        val backfilled = licenseManager.syncLocalKeysToCloud(cloudKeys)
                        if (backfilled > 0) {
                            appendLog(
                                "☁ Synced $backfilled local license key(s) to Firebase Cloud ($activeUid).",
                                LogSeverity.SUCCESS
                            )
                        }
                    }
                }
        }

        viewModelScope.launch {
            firestoreRepo.observeVaultModules()
                .catch { e ->
                    if (e is CancellationException) throw e
                    if (currentAuthUid != null) {
                        appendLog("⚠️ Cloud vault sync notice: ${e.localizedMessage ?: "Retry pending"}", LogSeverity.WARNING)
                    }
                }
                .collect { cloudUpdates ->
                    if (currentAuthUid == null || cloudUpdates.isEmpty()) {
                        return@collect
                    }
                    val applied = provisioner.applyCloudVaultUpdates(cloudUpdates)
                    if (applied > 0) {
                        refreshVaultAfterAdminChange("☁ Online vault update synced ($applied file(s) • requirements auto-verified)")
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

    fun updateCloudAuthUser(uid: String?) {
        val normalized = uid?.takeIf { it.isNotBlank() }
        if (currentAuthUid == normalized) return
        currentAuthUid = normalized
        didInitialCloudBackfill = false
        if (normalized != null) {
            viewModelScope.launch {
                val cloudConfig = firestoreRepo.fetchUserConfig().getOrNull()
                if (cloudConfig != null) {
                    prefs.saveSandboxConfig(cloudConfig)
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
        val wasRunning = EngineRuntimeController.isRunning()
        if (wasRunning) {
            EngineRuntimeController.stopAutomation(
                context = appContext,
                status = HostRuntimeStatus.STOPPED,
                label = "Locked",
                logMessage = "🔒 $reason",
                logSeverity = LogSeverity.ERROR
            )
        }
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
    }

    fun appendLog(text: String, severity: LogSeverity = LogSeverity.INFO) {
        EngineRuntimeController.appendLog(text, severity)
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
                onStartRequested = { target -> onStartClickedInternal(target) },
                onRunStandaloneScript = { fileName -> runCliModule(fileName) },
                onStopRequested = { onStopClicked() },
                onRestartRequested = { onRestartClicked() },
                onClearConsole = { clearConsole() },
                onVerifyKey = { key -> verifyLicenseKey(key, startOnSuccess = false) }
            )
        }
    }

    fun onStartClicked() {
        onStartClickedInternal(null)
    }

    private fun onStartClickedInternal(targetScript: String?) {
        val state = _uiState.value
        if (state.sandboxConfig.maintenanceEnabled) {
            EngineRuntimeController.stopAutomation(
                context = appContext,
                status = HostRuntimeStatus.STOPPED,
                label = "Maintenance",
                logMessage = "🛠️ Maintenance Mode active — check Telegram channel for updates.",
                logSeverity = LogSeverity.WARNING
            )
            _uiState.update { it.copy(showMaintenanceDialog = true, sandboxLabel = "Maintenance") }
            return
        }
        if (!state.isLicenseActive) {
            wizardTargetScript = targetScript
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
        if (EngineRuntimeController.isRunning()) {
            appendLog("⚡ Engine already running (${state.activeSquads.size} active squads).", LogSeverity.ACCENT)
            return
        }
        wizardTargetScript = targetScript
        beginInteractiveTermuxWizard()
    }

    fun onStopClicked() {
        wizardTargetScript = null
        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.NONE,
                wizardOptions = emptyList()
            )
        }
        EngineRuntimeController.stopAutomation(
            context = appContext,
            status = HostRuntimeStatus.STOPPED,
            label = "Stopped"
        )
    }

    fun onRestartClicked() {
        val state = _uiState.value
        if (state.sandboxConfig.maintenanceEnabled) {
            EngineRuntimeController.stopAutomation(
                context = appContext,
                status = HostRuntimeStatus.STOPPED,
                label = "Maintenance",
                logMessage = "🛠️ Maintenance Mode active — check Telegram channel for updates.",
                logSeverity = LogSeverity.WARNING
            )
            _uiState.update { it.copy(showMaintenanceDialog = true, sandboxLabel = "Maintenance") }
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
        EngineRuntimeController.stopAutomation(
            context = appContext,
            status = HostRuntimeStatus.READY,
            label = "Setup",
            logMessage = "↻ Restarting SR TermHost background engine...",
            logSeverity = LogSeverity.ACCENT
        )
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
            if (currentAuthUid != null) {
                firestoreRepo.saveUserConfig(updatedCfg)
            }
        }
        launchBotExecution(
            region = wizardRegion,
            botCount = wizardCount,
            guildId = wizardGuildId,
            existingOnly = wizardExistingOnly,
            proxyMode = wizardProxyMode,
            customProxy = resolvedCustom,
            autoFallback = cfg.autoFallback,
            targetScriptName = wizardTargetScript
        )
        wizardTargetScript = null
    }

    private fun clearConsole() {
        EngineRuntimeController.clearLogs()
        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.NONE,
                wizardOptions = emptyList()
            )
        }
    }

    private fun runCliModule(fileName: String) {
        val state = _uiState.value
        if (!state.isLicenseActive) {
            _uiState.update {
                it.copy(
                    showLicenseDialog = true,
                    licenseError = null,
                    pendingStartAfterUnlock = false
                )
            }
            appendLog("🔒 License verification required before running $fileName.", LogSeverity.WARNING)
            return
        }
        EngineRuntimeController.runStandaloneVaultScript(appContext, fileName, state.sandboxConfig)
    }

    private fun launchBotExecution(
        region: String,
        botCount: Int,
        guildId: String,
        existingOnly: Boolean,
        proxyMode: String,
        customProxy: String,
        autoFallback: Boolean,
        targetScriptName: String? = null
    ) {
        EngineRuntimeController.startAutomation(
            context = appContext,
            region = region,
            botCount = botCount,
            guildId = guildId,
            existingOnly = existingOnly,
            proxyMode = proxyMode,
            customProxy = customProxy,
            autoFallback = autoFallback,
            targetScriptName = targetScriptName
        )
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
            EngineRuntimeController.stopAutomation(
                context = appContext,
                status = HostRuntimeStatus.READY,
                label = "Ready",
                logMessage = "🔒 Session locked. Key preserved until Admin deletes or resets it.",
                logSeverity = LogSeverity.WARNING
            )
            licenseManager.deactivateSession()
            _uiState.update {
                it.copy(
                    activeLicense = null,
                    wizardStage = TermuxWizardStage.NONE,
                    wizardOptions = emptyList(),
                    showLicenseDialog = false
                )
            }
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
            if (currentAuthUid != null) {
                firestoreRepo.saveUserConfig(config)
            }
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
            res.onSuccess { outcome ->
                if (outcome.syncedToCloud) {
                    appendLog("🗝️ License key saved to Firebase Cloud: ${outcome.key.keyCode}", LogSeverity.SUCCESS)
                    _uiState.update {
                        it.copy(adminFileStatusMessage = "☁ Saved ${outcome.key.keyCode} to Firebase Cloud")
                    }
                } else if (currentAuthUid == null) {
                    appendLog("🗝️ License key saved locally: ${outcome.key.keyCode}", LogSeverity.SUCCESS)
                    _uiState.update {
                        it.copy(adminFileStatusMessage = "🗝️ Saved ${outcome.key.keyCode} locally (Connect Google in Admin for Cloud Sync)")
                    }
                } else {
                    val errMsg = outcome.cloudError ?: "Pending cloud connection"
                    appendLog("⚠️ Key ${outcome.key.keyCode} cached locally (Firebase: $errMsg)", LogSeverity.WARNING)
                    _uiState.update {
                        it.copy(adminFileStatusMessage = "Saved locally; Firebase sync pending: $errMsg")
                    }
                }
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
                val onlineCount = pushVaultFilesOnline(result.extractedFiles)
                val cloudNote = if (onlineCount > 0) " • synced $onlineCount online" else ""
                refreshVaultAfterAdminChange(
                    "Imported & encrypted ${result.extractedFiles.size} file(s): ${result.extractedFiles.joinToString()}$cloudNote"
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
                val onlineCount = pushVaultFilesOnline(result.extractedFiles)
                val cloudNote = if (onlineCount > 0) " • synced $onlineCount online" else ""
                refreshVaultAfterAdminChange(
                    "Extracted & encrypted ${result.extractedFiles.size} file(s)$skippedText$cloudNote — ready to run"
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
                val onlineCount = pushVaultFilesOnline(listOf(fileName))
                val cloudNote = if (onlineCount > 0) " & updated online" else ""
                refreshVaultAfterAdminChange("Saved & encrypted $fileName in vault$cloudNote")
            } else {
                _uiState.update { it.copy(adminFileStatusMessage = "Failed to save $fileName") }
            }
        }
    }

    fun deleteAdminModule(fileName: String) {
        viewModelScope.launch {
            val ok = provisioner.deleteWorkspaceFile(fileName)
            if (ok) {
                if (currentAuthUid != null) {
                    firestoreRepo.markVaultModuleDeleted(fileName)
                }
                val cloudNote = if (currentAuthUid != null) " & removed online" else ""
                refreshVaultAfterAdminChange("Deleted $fileName from encrypted vault$cloudNote")
            } else {
                _uiState.update { it.copy(adminFileStatusMessage = "Could not delete $fileName") }
            }
        }
    }

    fun runAdminModule(fileName: String) {
        if (fileName in setOf("main.py", "br_engine.py")) {
            _uiState.update {
                it.copy(
                    showAdminPanelDialog = false,
                    adminFileStatusMessage = "Starting $fileName..."
                )
            }
            onStartClickedInternal(fileName)
        } else {
            _uiState.update {
                it.copy(
                    showAdminPanelDialog = false,
                    adminFileStatusMessage = "Running $fileName in Live Console..."
                )
            }
            EngineRuntimeController.runStandaloneVaultScript(appContext, fileName, _uiState.value.sandboxConfig)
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

    private suspend fun pushVaultFilesOnline(fileNames: List<String>): Int {
        if (currentAuthUid == null || fileNames.isEmpty()) return 0
        var synced = 0
        for (name in fileNames.distinct()) {
            val content = provisioner.readWorkspaceFile(name) ?: continue
            val res = firestoreRepo.upsertVaultModule(name, content)
            if (res.isSuccess) synced++
        }
        return synced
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
            if (currentAuthUid != null) {
                firestoreRepo.saveUserConfig(updated)
            }
            if (enabled) {
                EngineRuntimeController.stopAutomation(
                    context = appContext,
                    status = HostRuntimeStatus.STOPPED,
                    label = "Maintenance",
                    logMessage = "🛠️ Maintenance Mode enabled by Admin.",
                    logSeverity = LogSeverity.WARNING
                )
            } else {
                EngineRuntimeController.setIdleLabel(HostRuntimeStatus.READY, "Ready")
                appendLog("✅ Maintenance Mode disabled by Admin.", LogSeverity.SUCCESS)
            }
            _uiState.update {
                it.copy(
                    sandboxLabel = if (enabled) "Maintenance" else "Ready",
                    adminFileStatusMessage = if (enabled) "Maintenance Mode ON" else "Maintenance Mode OFF"
                )
            }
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
