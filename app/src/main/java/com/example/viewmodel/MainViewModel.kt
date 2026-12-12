package com.example.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.local.AppPreferences
import com.example.data.local.LicenseKeySummary
import com.example.data.local.LicenseManager
import com.example.data.local.LicenseValidationResult
import com.example.data.local.SandboxConfig
import com.example.data.local.SrDatabase
import com.example.data.remote.AdminControlPolicy
import com.example.data.remote.BlockedDeviceRecord
import com.example.data.remote.DevicePresenceInfo
import com.example.data.remote.FirebaseManager
import com.example.data.remote.FirestoreRepository
import com.example.data.remote.RealtimeVaultSyncRepository
import com.example.data.remote.TamperAlertRecord
import com.example.engine.ActiveSquadInfo
import com.example.engine.BotAccount
import com.example.engine.ClanGlorySummary
import com.example.engine.CommandProcessor
import com.example.engine.ConsoleLogLine
import com.example.engine.GlorySnapshot
import com.example.engine.LogSeverity
import com.example.engine.RequirementStatus
import com.example.engine.VaultModuleInfo
import com.example.engine.WorkspaceDataRepository
import com.example.engine.WorkspaceProvisioner
import com.example.engine.WorkspaceReport
import com.example.service.EngineRuntimeController
import android.util.Log
import com.example.data.remote.AiPreflightReport
import com.example.data.remote.AiUiState
import com.example.data.remote.VaultAiInspector
import com.example.engine.VaultScriptRuntime
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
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
    GUILD_ID
}

enum class AppEntryStage {
    SPLASH,
    VIP_GATE,
    CONSOLE
}

data class WizardQuickOption(
    val inputValue: String,
    val label: String
)

data class MainUiState(
    val entryStage: AppEntryStage = AppEntryStage.SPLASH,
    val hostStatus: HostRuntimeStatus = HostRuntimeStatus.READY,
    val sandboxLabel: String = "Ready",
    val consoleLogs: List<ConsoleLogLine> = emptyList(),
    val commandInput: String = "",
    val wizardStage: TermuxWizardStage = TermuxWizardStage.NONE,
    val wizardOptions: List<WizardQuickOption> = emptyList(),
    val activeLicense: LicenseKeySummary? = null,
    val currentDeviceId: String = "",
    val deviceShieldId: String = "SHIELD-00000",
    val isAdminSession: Boolean = false,
    val nowMs: Long = System.currentTimeMillis(),
    val sandboxConfig: SandboxConfig = SandboxConfig(),
    val adminPolicy: AdminControlPolicy = AdminControlPolicy(),
    val workspaceReport: WorkspaceReport? = null,
    val vaultModules: List<VaultModuleInfo> = emptyList(),
    val requirements: List<RequirementStatus> = emptyList(),
    val adminFileStatusMessage: String? = null,
    val latestGeneratedKey: String? = null,
    val loadedAccounts: List<BotAccount> = emptyList(),
    val activeSquads: List<ActiveSquadInfo> = emptyList(),
    val clanHistory: List<ClanGlorySummary> = emptyList(),
    val glorySnapshot: GlorySnapshot = GlorySnapshot(718L, "Synced"),
    val allAdminKeys: List<LicenseKeySummary> = emptyList(),
    val liveDevices: List<DevicePresenceInfo> = emptyList(),
    val blockedDevices: List<BlockedDeviceRecord> = emptyList(),
    val tamperAlerts: List<TamperAlertRecord> = emptyList(),
    val isTgBotRunning: Boolean = false,
    val tgFailoverStatus: String = "BOT STOPPED",
    val isRtdbConnected: Boolean = false,
    val isSyncingStatus: Boolean = false,
    val isPreparingStart: Boolean = false,
    val startLoadingStage: String = "",
    val aiUiState: AiUiState = AiUiState.Idle,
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

    val isDeviceBlocked: Boolean
        get() = deviceShieldId.isNotBlank() &&
            blockedDevices.any { it.shieldId.equals(deviceShieldId, ignoreCase = true) }

    val isForceUpdateBlocked: Boolean
        get() = adminPolicy.forceUpdateGate && BuildConfig.VERSION_CODE < adminPolicy.minVersionCode

    val effectiveUnlocked: Boolean
        get() = isAdminSession || isLicenseActive || !adminPolicy.vipOnlyMode
}

class MainViewModel(
    private val appContext: Context,
    private val firestoreRepo: FirestoreRepository,
    initialUserId: String? = null
) : ViewModel() {

    private val database = SrDatabase.getInstance(appContext)
    private val prefs = AppPreferences(appContext)
    private val rtdbRepo = RealtimeVaultSyncRepository(appContext)
    private val licenseManager = LicenseManager(appContext, database.licenseDao(), prefs, firestoreRepo, rtdbRepo)
    private val provisioner = WorkspaceProvisioner(appContext)
    private val dataRepo = WorkspaceDataRepository(provisioner)
    private val commandProcessor = CommandProcessor(provisioner, dataRepo)
    private val coordinator = OwnerControlCoordinator(appContext, licenseManager, rtdbRepo, provisioner)
    private val aiInspector = VaultAiInspector()

    @Volatile private var currentAuthUid: String? = initialUserId?.takeIf { it.isNotBlank() }
    @Volatile private var didInitialCloudBackfill = false

    // Wizard selections
    private var wizardCount: Int = 8
    private var wizardExistingOnly: Boolean = false
    private var wizardRegion: String = "IND"
    private var wizardGuildId: String = "3057112074"
    private var wizardTargetScript: String? = null

    private val _uiState = MutableStateFlow(
        MainUiState(
            consoleLogs = EngineRuntimeController.logs.value,
            isRtdbConnected = rtdbRepo.isConnected(),
            isTgBotRunning = EngineRuntimeController.tgBotRunning.value,
            tgFailoverStatus = EngineRuntimeController.tgFailoverStatus.value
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
            EngineRuntimeController.tgBotRunning.collect { running ->
                _uiState.update { it.copy(isTgBotRunning = running) }
            }
        }
        viewModelScope.launch {
            EngineRuntimeController.tgFailoverStatus.collect { status ->
                _uiState.update { it.copy(tgFailoverStatus = status) }
            }
        }
        viewModelScope.launch {
            EngineRuntimeController.snapshot.collect { snap ->
                _uiState.update { state ->
                    val shouldSyncLabel = snap.isRunning ||
                        (state.wizardStage == TermuxWizardStage.NONE &&
                            !state.adminPolicy.maintenanceEnabled &&
                            state.sandboxLabel != "Locked")
                    state.copy(
                        hostStatus = snap.hostStatus,
                        sandboxLabel = if (shouldSyncLabel) snap.sandboxLabel else state.sandboxLabel,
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
            val startedAt = System.currentTimeMillis()
            val deviceId = licenseManager.getCurrentDeviceId()
            val shieldId = LicenseManager.computeShieldId(deviceId)
            val report = VaultScriptRuntime.ensureRequirementsInstalledFirst(
                provisioner = provisioner,
                extraPackages = emptyList(),
                onLog = ::appendLog
            )
            val modules = provisioner.listVaultModules()
            val accounts = dataRepo.loadAccounts()
            val clans = dataRepo.loadClanHistory()
            val glory = dataRepo.loadGlorySnapshot()

            if (currentAuthUid != null) {
                firestoreRepo.fetchUserConfig().getOrNull()?.let { remoteCfg ->
                    val localBypass = prefs.sandboxConfigFlow.first().bypassEnabled
                    prefs.saveSandboxConfig(remoteCfg.copy(bypassEnabled = localBypass))
                }
            }

            val localPolicy = prefs.adminPolicyFlow.first()
            val remotePolicy = rtdbRepo.fetchAdminPolicy()
            val activePolicy = if (remotePolicy != null && remotePolicy.updatedAtMs >= localPolicy.updatedAtMs) {
                prefs.saveAdminPolicy(remotePolicy)
                remotePolicy
            } else {
                localPolicy
            }

            val savedKey = prefs.activeLicenseKeyFlow.first()
            var restoredLicense: LicenseKeySummary? = null
            if (!savedKey.isNullOrBlank()) {
                when (val result = licenseManager.checkExistingActiveKey(savedKey)) {
                    is LicenseValidationResult.Valid -> restoredLicense = result.key
                    is LicenseValidationResult.Invalid -> prefs.setActiveLicenseKey(null)
                }
            }

            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed < 900L) delay(900L - elapsed)

            _uiState.update { state ->
                val updated = state.copy(
                    currentDeviceId = deviceId,
                    deviceShieldId = shieldId,
                    activeLicense = restoredLicense,
                    adminPolicy = activePolicy,
                    workspaceReport = report,
                    vaultModules = modules,
                    requirements = report.requirements,
                    loadedAccounts = accounts,
                    clanHistory = clans,
                    glorySnapshot = glory,
                    isRtdbConnected = rtdbRepo.isConnected(),
                    sandboxLabel = if (activePolicy.maintenanceEnabled) "Maintenance"
                    else if (report.missingFiles.isEmpty()) "Ready" else "Partial"
                )
                updated.copy(entryStage = resolveRequiredStage(updated))
            }

            if (activePolicy.telegramBotRunning && activePolicy.decodedBotToken().isNotBlank()) {
                startTelegramLoopInternal(shieldId)
            }
            coordinator.reportDevicePresence(deviceId, shieldId, restoredLicense)

            appendLog(
                "🔐 [VAULT] ${modules.size} encrypted module(s) ready — decrypts in memory before execution.",
                LogSeverity.INFO
            )
            if (report.missingFiles.isNotEmpty()) {
                appendLog("⚠️ Auto-setup notice: missing ${report.missingFiles.joinToString()}", LogSeverity.WARNING)
            }
        }

        viewModelScope.launch {
            prefs.sandboxConfigFlow.collect { cfg ->
                _uiState.update { it.copy(sandboxConfig = cfg) }
            }
        }

        viewModelScope.launch {
            prefs.adminPolicyFlow.collect { policy ->
                _uiState.update { state ->
                    val next = state.copy(adminPolicy = policy)
                    val targetStage = if (state.entryStage == AppEntryStage.SPLASH) AppEntryStage.SPLASH
                    else resolveRequiredStage(next)
                    next.copy(entryStage = targetStage)
                }
            }
        }

        viewModelScope.launch {
            rtdbRepo.observeAdminPolicy()
                .catch { e -> if (e is CancellationException) throw e }
                .collect { remote ->
                    if (remote == null) return@collect
                    prefs.saveAdminPolicy(remote)
                    if (remote.maintenanceEnabled && !_uiState.value.isAdminSession) {
                        EngineRuntimeController.stopAutomation(
                            context = appContext,
                            status = HostRuntimeStatus.STOPPED,
                            label = "Maintenance",
                            logMessage = "🛠️ Server Maintenance Mode activated by Admin.",
                            logSeverity = LogSeverity.WARNING
                        )
                    }
                    if (remote.telegramBotRunning && remote.decodedBotToken().isNotBlank()) {
                        val shieldId = _uiState.value.deviceShieldId
                        if (shieldId.isNotBlank()) startTelegramLoopInternal(shieldId)
                    } else if (!remote.telegramBotRunning && EngineRuntimeController.isTelegramBotRunning()) {
                        EngineRuntimeController.stopTelegramBotLoop(appContext)
                    }
                }
        }

        viewModelScope.launch {
            rtdbRepo.observeDevicePresence()
                .catch { e -> if (e is CancellationException) throw e }
                .collect { devices -> _uiState.update { it.copy(liveDevices = devices) } }
        }

        viewModelScope.launch {
            rtdbRepo.observeBlockedDevices()
                .catch { e -> if (e is CancellationException) throw e }
                .collect { blocked ->
                    _uiState.update { state ->
                        val next = state.copy(blockedDevices = blocked)
                        val stage = if (state.entryStage == AppEntryStage.SPLASH) AppEntryStage.SPLASH
                        else resolveRequiredStage(next)
                        next.copy(entryStage = stage)
                    }
                    if (_uiState.value.isDeviceBlocked && !_uiState.value.isAdminSession && EngineRuntimeController.isRunning()) {
                        EngineRuntimeController.stopAutomation(
                            context = appContext,
                            status = HostRuntimeStatus.STOPPED,
                            label = "Blocked",
                            logMessage = "🚫 Device Shield blocked by Admin.",
                            logSeverity = LogSeverity.ERROR
                        )
                    }
                }
        }

        viewModelScope.launch {
            rtdbRepo.observeTamperAlerts()
                .catch { e -> if (e is CancellationException) throw e }
                .collect { alerts -> _uiState.update { it.copy(tamperAlerts = alerts) } }
        }

        observeVaultAndLicenses()
    }

    private fun observeVaultAndLicenses() {
        viewModelScope.launch {
            licenseManager.observeCloudLicenses()
                .catch { e ->
                    if (e is CancellationException) throw e
                    val fsEx = generateSequence<Throwable>(e) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (currentAuthUid != null) {
                        appendLog("⚠️ Firebase license sync warning: ${fsEx?.message ?: e.localizedMessage}", LogSeverity.WARNING)
                    }
                }
                .collect { cloudKeys ->
                    val activeUid = currentAuthUid ?: return@collect
                    if (cloudKeys.isNotEmpty()) licenseManager.cacheCloudKeysLocally(cloudKeys)
                    if (!didInitialCloudBackfill) {
                        didInitialCloudBackfill = true
                        val backfilled = licenseManager.syncLocalKeysToCloud(cloudKeys)
                        if (backfilled > 0) {
                            appendLog("☁ Synced $backfilled key(s) to Firebase ($activeUid).", LogSeverity.SUCCESS)
                        }
                    }
                }
        }

        viewModelScope.launch {
            firestoreRepo.observeVaultModules()
                .catch { e -> if (e is CancellationException) throw e }
                .collect { cloudUpdates ->
                    if (currentAuthUid == null || cloudUpdates.isEmpty()) return@collect
                    val applied = provisioner.applyCloudVaultUpdates(cloudUpdates)
                    if (applied > 0) {
                        refreshVaultAfterAdminChange("☁ Online vault update synced ($applied file(s))")
                    }
                }
        }

        viewModelScope.launch {
            licenseManager.observeRealtimeLicenses()
                ?.catch { e -> if (e is CancellationException) throw e }
                ?.collect { rtdbKeys ->
                    if (rtdbKeys.isNotEmpty()) licenseManager.cacheCloudKeysLocally(rtdbKeys)
                }
        }

        viewModelScope.launch {
            rtdbRepo.observeVaultModules()
                .catch { e -> if (e is CancellationException) throw e }
                .collect { rtdbUpdates ->
                    if (rtdbUpdates.isNotEmpty()) {
                        val applied = provisioner.applyCloudVaultUpdates(rtdbUpdates)
                        if (applied > 0) {
                            refreshVaultAfterAdminChange("☁ Live RTDB vault update synced ($applied file(s) • encrypted)")
                        }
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
    }

    private fun resolveRequiredStage(state: MainUiState): AppEntryStage {
        if (state.isAdminSession) return AppEntryStage.CONSOLE
        if (state.isDeviceBlocked || state.adminPolicy.maintenanceEnabled || state.isForceUpdateBlocked) {
            return AppEntryStage.VIP_GATE
        }
        if (state.adminPolicy.vipOnlyMode && !state.isLicenseActive) {
            return AppEntryStage.VIP_GATE
        }
        return AppEntryStage.CONSOLE
    }

    private fun startTelegramLoopInternal(shieldId: String) {
        EngineRuntimeController.startTelegramBotLoop(
            context = appContext,
            shieldId = shieldId,
            botEngine = coordinator.telegramBotEngine,
            policyProvider = { _uiState.value.adminPolicy },
            onPolicyMutated = { mutated -> saveAdminPolicyInternal(mutated) }
        )
    }

    fun updateCloudAuthUser(uid: String?) {
        val normalized = uid?.takeIf { it.isNotBlank() }
        if (currentAuthUid == normalized) return
        currentAuthUid = normalized
        didInitialCloudBackfill = false
        if (normalized != null) {
            viewModelScope.launch {
                firestoreRepo.fetchUserConfig().getOrNull()?.let { remoteCfg ->
                    val localBypass = prefs.sandboxConfigFlow.first().bypassEnabled
                    prefs.saveSandboxConfig(remoteCfg.copy(bypassEnabled = localBypass))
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
        _uiState.update { state ->
            val next = state.copy(
                activeLicense = null,
                wizardStage = TermuxWizardStage.NONE,
                wizardOptions = emptyList(),
                hostStatus = if (wasRunning) HostRuntimeStatus.STOPPED else state.hostStatus,
                sandboxLabel = if (wasRunning) "Locked" else "Ready"
            )
            next.copy(entryStage = if (state.entryStage == AppEntryStage.SPLASH) AppEntryStage.SPLASH else resolveRequiredStage(next))
        }
    }

    fun onVipGateActivateInput(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(licenseError = "Enter your VIP License Key or Admin Key.") }
            return
        }
        // Admin secret key entered directly inside VIP Key gate logs straight into Admin Control Center
        if (licenseManager.isValidAdminAuthorization(trimmed)) {
            _uiState.update {
                it.copy(
                    isAdminSession = true,
                    entryStage = AppEntryStage.CONSOLE,
                    showAdminPanelDialog = true,
                    licenseError = null,
                    adminGateError = null
                )
            }
            appendLog("👑 Owner Admin signed in via VIP Gate -> Control Center.", LogSeverity.SUCCESS)
            return
        }

        val state = _uiState.value
        if (state.isDeviceBlocked) {
            _uiState.update { it.copy(licenseError = "Device Shield ${state.deviceShieldId} is blocked by Admin.") }
            return
        }
        if (state.adminPolicy.maintenanceEnabled) {
            _uiState.update { it.copy(licenseError = state.adminPolicy.maintenanceMessage) }
            return
        }
        if (state.isForceUpdateBlocked) {
            _uiState.update { it.copy(licenseError = "Update required: versionCode ${state.adminPolicy.minVersionCode}+") }
            return
        }

        viewModelScope.launch {
            val blockedSet = state.blockedDevices.map { it.shieldId.uppercase() }.toSet()
            when (val result = licenseManager.verifyAndActivateKey(trimmed, blockedShieldIds = blockedSet)) {
                is LicenseValidationResult.Valid -> {
                    _uiState.update {
                        it.copy(
                            activeLicense = result.key,
                            entryStage = AppEntryStage.CONSOLE,
                            showLicenseDialog = false,
                            licenseError = null,
                            pendingStartAfterUnlock = false
                        )
                    }
                    coordinator.reportDevicePresence(state.currentDeviceId, state.deviceShieldId, result.key)
                    val rem = LicenseManager.formatCountdown(result.key.remainingMs(System.currentTimeMillis()))
                    FirebaseManager.logEvent(appContext, "license_verified", mapOf("devices" to "${result.key.boundDevices.size}/${result.key.maxDevices}"))
                    appendLog("🔑 VIP Key activated (${result.key.boundDevices.size}/${result.key.maxDevices} dev • $rem left)", LogSeverity.SUCCESS)
                }
                is LicenseValidationResult.Invalid -> {
                    _uiState.update { it.copy(licenseError = result.reason) }
                }
            }
        }
    }

    fun continueFreeToConsole() {
        val state = _uiState.value
        if (!state.adminPolicy.vipOnlyMode && !state.adminPolicy.maintenanceEnabled && !state.isDeviceBlocked && !state.isForceUpdateBlocked) {
            _uiState.update { it.copy(entryStage = AppEntryStage.CONSOLE, licenseError = null) }
            viewModelScope.launch {
                coordinator.reportDevicePresence(state.currentDeviceId, state.deviceShieldId, state.activeLicense)
            }
        }
    }

    fun syncCloudStatus() {
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingStatus = true, licenseError = null) }
            val remote = rtdbRepo.fetchAdminPolicy()
            if (remote != null) {
                prefs.saveAdminPolicy(remote)
            }
            val savedKey = prefs.activeLicenseKeyFlow.first()
            if (!savedKey.isNullOrBlank()) {
                when (val res = licenseManager.checkExistingActiveKey(savedKey)) {
                    is LicenseValidationResult.Valid -> _uiState.update { it.copy(activeLicense = res.key) }
                    is LicenseValidationResult.Invalid -> {
                        prefs.setActiveLicenseKey(null)
                        _uiState.update { it.copy(activeLicense = null) }
                    }
                }
            }
            val state = _uiState.value
            coordinator.reportDevicePresence(state.currentDeviceId, state.deviceShieldId, state.activeLicense)
            _uiState.update { cur ->
                cur.copy(
                    isSyncingStatus = false,
                    isRtdbConnected = rtdbRepo.isConnected(),
                    entryStage = resolveRequiredStage(cur)
                )
            }
        }
    }

    fun signOutAdmin() {
        _uiState.update { state ->
            val next = state.copy(
                isAdminSession = false,
                showAdminPanelDialog = false,
                adminFileStatusMessage = null
            )
            next.copy(entryStage = resolveRequiredStage(next))
        }
        appendLog("🔒 Signed out from Admin session.", LogSeverity.INFO)
    }

    fun openAdminCenterDirectly() {
        if (_uiState.value.isAdminSession) {
            _uiState.update { it.copy(showAdminPanelDialog = true) }
        } else {
            openAdminGate()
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

    fun executeQuickMacro(macroCommand: String) {
        if (_uiState.value.adminPolicy.terminalInputLock && !_uiState.value.isAdminSession) {
            appendLog("🔒 Terminal input is locked by Admin.", LogSeverity.WARNING)
            return
        }
        _uiState.update { it.copy(commandInput = macroCommand) }
        submitCommand()
    }

    fun submitCommand() {
        val state = _uiState.value
        if (state.adminPolicy.terminalInputLock && !state.isAdminSession) {
            appendLog("🔒 Terminal input is locked by Admin.", LogSeverity.WARNING)
            return
        }
        val cmd = state.commandInput
        if (cmd.isBlank()) return
        _uiState.update { it.copy(commandInput = "") }

        if (state.wizardStage != TermuxWizardStage.NONE) {
            handleWizardResponse(cmd.trim())
            return
        }

        viewModelScope.launch {
            commandProcessor.execute(
                rawCommand = cmd,
                config = _uiState.value.sandboxConfig,
                isUnlocked = _uiState.value.effectiveUnlocked,
                onLog = { line, sev -> appendLog(line, sev) },
                onStartRequested = { target, autoload -> onStartClickedInternal(target, autoload) },
                onRunStandaloneScript = { fileName -> runCliModule(fileName) },
                onStopRequested = { onStopClicked() },
                onRestartRequested = { onRestartClicked() },
                onClearConsole = { clearConsole() },
                onVerifyKey = { key -> verifyLicenseKey(key, startOnSuccess = false) },
                onBypassToggle = { enabled -> toggleBypassMode(enabled) },
                onRequirementsSynced = { syncWorkspaceRequirements() },
                onAiCommand = { autoStart -> runAiPreflightAndAutoStart(autoStartAfterCheck = autoStart) },
                onFixCommand = { mode -> runCliFixCommand(mode) }
            )
        }
    }

    private suspend fun runCliFixCommand(mode: String) {
        appendLog("🔧 [FIX] Running diagnostics & auto-repair (${mode.ifBlank { "all" }})...", LogSeverity.ACCENT)
        val doDeps = mode.isBlank() || mode.contains("all") || mode.contains("dep") || mode.contains("pip") || mode.contains("start") || mode.contains("autoload")
        val doVault = mode.isBlank() || mode.contains("all") || mode.contains("vault") || mode.contains("gson") || mode.contains("token") || mode.contains("start") || mode.contains("autoload")

        if (doDeps) {
            val report = VaultScriptRuntime.ensureRequirementsInstalledFirst(
                provisioner = provisioner,
                extraPackages = emptyList(),
                onLog = ::appendLog
            )
            _uiState.update {
                it.copy(
                    workspaceReport = report,
                    vaultModules = provisioner.listVaultModules(),
                    requirements = report.requirements
                )
            }
            appendLog("✔ [FIX] Verified ${report.requirements.size} Python runtime dependencies.", LogSeverity.SUCCESS)
        }

        if (doVault) {
            val sealedCount = provisioner.reSealAllVaultModules()
            val cleanedTokens = dataRepo.clearExpiredOrCorruptTokenCache()
            val accounts = dataRepo.loadAccounts()
            _uiState.update {
                it.copy(
                    vaultModules = provisioner.listVaultModules(),
                    loadedAccounts = accounts
                )
            }
            appendLog(
                "✔ [FIX] Vault sealed ($sealedCount modules) | Cleaned $cleanedTokens stale token(s) | Accounts ready: ${accounts.size}",
                LogSeverity.SUCCESS
            )
        }

        val currentCfg = _uiState.value.sandboxConfig
        if (!currentCfg.bypassEnabled) {
            val armedCfg = currentCfg.copy(bypassEnabled = true)
            prefs.saveSandboxConfig(armedCfg)
            _uiState.update { it.copy(sandboxConfig = armedCfg) }
            appendLog("🛡️ [FIX] Anti-Ban SafePlay Bypass -> ON (OAuth 2019118525 + Dalvik/Unity headers + Gson null-guard)", LogSeverity.SUCCESS)
        } else {
            appendLog("🛡️ [FIX] Anti-Ban SafePlay & Gson R8/null-safe codecs verified active.", LogSeverity.SUCCESS)
        }

        if (mode.contains("start") || mode.contains("run") || mode.contains("autoload")) {
            val useAutoload = mode.contains("autoload")
            appendLog("🚀 [FIX] Diagnostics clean — launching main.py${if (useAutoload) " --autoload" else ""}...", LogSeverity.ACCENT)
            onStartClickedInternal("main.py", autoload = useAutoload)
        }
    }

    fun dismissAiBanner() {
        _uiState.update { it.copy(aiUiState = AiUiState.Idle) }
    }

    fun runAiPreflightAndAutoStart(autoStartAfterCheck: Boolean = true) {
        val state = _uiState.value
        if (!state.isAdminSession) {
            if (state.adminPolicy.maintenanceEnabled) {
                _uiState.update { it.copy(showMaintenanceDialog = true, sandboxLabel = "Maintenance") }
                return
            }
            if (state.adminPolicy.pauseRuntimeLaunches) {
                appendLog("⏸ Launches are paused temporarily by Admin.", LogSeverity.WARNING)
                return
            }
            if (state.adminPolicy.vipOnlyMode && !state.isLicenseActive) {
                _uiState.update {
                    it.copy(showLicenseDialog = true, licenseError = null, pendingStartAfterUnlock = false)
                }
                appendLog("🔒 License verification required before AI Check & Start.", LogSeverity.WARNING)
                return
            }
        }
        if (EngineRuntimeController.isRunning()) {
            appendLog("⚡ Engine already running (${state.activeSquads.size} active squads).", LogSeverity.ACCENT)
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(aiUiState = AiUiState.Loading) }
            try {
                // Step 1: Always install detected requirements FIRST
                val preReport = VaultScriptRuntime.ensureRequirementsInstalledFirst(
                    provisioner = provisioner,
                    extraPackages = emptyList(),
                    onLog = ::appendLog
                )
                val modules = provisioner.listVaultModules()
                _uiState.update {
                    it.copy(
                        workspaceReport = preReport,
                        vaultModules = modules,
                        requirements = preReport.requirements
                    )
                }

                // Step 2: Run Gemini AI check (streaming structured JSON with failover)
                val aiReport: AiPreflightReport = aiInspector.inspectAndDiagnose(
                    provisioner = provisioner,
                    sandboxConfig = _uiState.value.sandboxConfig,
                    onStreamingStatus = { status ->
                        _uiState.update { it.copy(aiUiState = AiUiState.Streaming(status)) }
                    }
                )

                // Step 3: Install any additional AI-discovered packages BEFORE starting execution
                if (aiReport.requiredPackages.isNotEmpty()) {
                    val postReport = VaultScriptRuntime.ensureRequirementsInstalledFirst(
                        provisioner = provisioner,
                        extraPackages = aiReport.requiredPackages,
                        onLog = ::appendLog
                    )
                    _uiState.update {
                        it.copy(
                            workspaceReport = postReport,
                            vaultModules = provisioner.listVaultModules(),
                            requirements = postReport.requirements
                        )
                    }
                }

                appendLog("🤖 [AI CHECK • ${aiReport.modelUsed}] ${aiReport.howItWorks}", LogSeverity.ACCENT)
                appendLog(
                    "🧬 [AI VERIFIED] Prefix=${aiReport.resolvedNickPrefix} | Bio=${aiReport.resolvedBioSummary} | SafePlay Bypass=${if (aiReport.recommendBypassOn) "ON" else "OFF"}",
                    LogSeverity.SUCCESS
                )
                aiReport.detectedIssues.forEach { issue ->
                    appendLog("⚠️ [AI RISK] $issue", LogSeverity.WARNING)
                }
                aiReport.fixesApplied.forEach { fix ->
                    appendLog("🛠 [AI FIX] $fix", LogSeverity.SUCCESS)
                }

                val currentCfg = _uiState.value.sandboxConfig
                val finalBypass = if (aiReport.recommendBypassOn) true else currentCfg.bypassEnabled
                if (finalBypass != currentCfg.bypassEnabled) {
                    val updatedCfg = currentCfg.copy(bypassEnabled = finalBypass)
                    prefs.saveSandboxConfig(updatedCfg)
                    _uiState.update { it.copy(sandboxConfig = updatedCfg) }
                    appendLog("🛡️ [AI] Enabled SafePlay Anti-Ban Bypass automatically.", LogSeverity.SUCCESS)
                }

                _uiState.update { it.copy(aiUiState = AiUiState.Success(aiReport)) }

                if (autoStartAfterCheck && aiReport.readyToStart) {
                    val overrides = VaultScriptRuntime.parseVaultOverrides(provisioner)
                    val targetRegion = overrides.defaultRegionOverride.ifBlank {
                        aiReport.recommendedRegion.ifBlank { currentCfg.region.ifBlank { "IND" } }
                    }
                    val targetBots = overrides.defaultBotCountOverride.takeIf { it in 1..25 } ?: currentCfg.botCount
                    val targetGuild = overrides.clanIdOverride.ifBlank { currentCfg.guildId }

                    appendLog(
                        "🚀 [AI AUTO-START] Requirements ready & check passed — starting $targetRegion ($targetBots bots, Guild ${targetGuild.ifBlank { "0" }})...",
                        LogSeverity.SUCCESS
                    )
                    launchBotExecution(
                        region = targetRegion,
                        botCount = targetBots,
                        guildId = targetGuild,
                        existingOnly = false,
                        autoFallback = currentCfg.autoFallback,
                        targetScriptName = "main.py",
                        bypassEnabled = finalBypass,
                        extraAiPackages = aiReport.requiredPackages
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e("MainViewModel", "AI preflight check timed out", e)
                val msg = "AI inspection timed out. Check connection or tap START directly."
                _uiState.update { it.copy(aiUiState = AiUiState.Error(msg)) }
                appendLog("✖ [AI CHECK] $msg", LogSeverity.ERROR)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MainViewModel", "AI preflight check failed", e)
                val msg = e.localizedMessage ?: "AI script check failed."
                _uiState.update { it.copy(aiUiState = AiUiState.Error(msg)) }
                appendLog("✖ [AI CHECK] $msg", LogSeverity.ERROR)
            }
        }
    }

    fun onStartClicked() {
        onStartClickedInternal(null, autoload = false)
    }

    private fun onStartClickedInternal(targetScript: String?, autoload: Boolean = false) {
        val state = _uiState.value
        if (!state.isAdminSession) {
            if (state.adminPolicy.maintenanceEnabled) {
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
            if (state.adminPolicy.pauseRuntimeLaunches) {
                appendLog("⏸ Launches are paused temporarily by Admin.", LogSeverity.WARNING)
                return
            }
            if (state.adminPolicy.vipOnlyMode && !state.isLicenseActive) {
                wizardTargetScript = targetScript
                _uiState.update {
                    it.copy(showLicenseDialog = true, licenseError = null, pendingStartAfterUnlock = true)
                }
                appendLog("🔒 License verification required before START.", LogSeverity.WARNING)
                return
            }
        }
        if (EngineRuntimeController.isRunning()) {
            appendLog("⚡ Engine already running (${state.activeSquads.size} active squads).", LogSeverity.ACCENT)
            return
        }
        if (state.isPreparingStart) {
            appendLog("⏳ Decrypt & requirement installer is already running...", LogSeverity.ACCENT)
            return
        }
        if (state.wizardStage != TermuxWizardStage.NONE) {
            appendLog("⚡ Setup wizard is already waiting for your selection above.", LogSeverity.ACCENT)
            return
        }
        wizardTargetScript = targetScript
        viewModelScope.launch {
            try {
                _uiState.update {
                    it.copy(
                        isPreparingStart = true,
                        startLoadingStage = "🔓 Decrypt Start — unlocking encrypted sandbox...",
                        sandboxLabel = "Decrypting"
                    )
                }
                appendLog("🔓 [DECRYPT START] Initializing encrypted vault & runtime loader...", LogSeverity.ACCENT)
                delay(280L)

                _uiState.update {
                    it.copy(startLoadingStage = "📦 Loading — installing Python requirements...")
                }
                val report = VaultScriptRuntime.ensureRequirementsInstalledFirst(
                    provisioner = provisioner,
                    extraPackages = emptyList(),
                    onLog = ::appendLog
                )
                delay(220L)

                _uiState.update {
                    it.copy(startLoadingStage = "🔐 Decrypting encrypted modules in memory...")
                }
                val modules = provisioner.listVaultModules()
                var decryptedModulesCount = 0
                var pyWrappedCount = 0
                modules.forEach { mod ->
                    val dec = provisioner.decryptVaultModuleInMemory(mod.fileName)
                    if (dec != null) {
                        decryptedModulesCount++
                        val (_, unwrapped) = VaultScriptRuntime.unwrapPythonObfuscationIfAny(dec.decryptedContent)
                        if (unwrapped) pyWrappedCount++
                    }
                }
                appendLog(
                    "🔓 [DECRYPT READY] Decrypted $decryptedModulesCount encrypted file(s) in RAM" +
                        if (pyWrappedCount > 0) " ($pyWrappedCount obfuscated script(s) unwrapped)" else "",
                    LogSeverity.SUCCESS
                )

                val accounts = dataRepo.loadAccounts()
                val overrides = VaultScriptRuntime.parseVaultOverrides(provisioner)
                _uiState.update {
                    it.copy(
                        isPreparingStart = false,
                        startLoadingStage = "",
                        workspaceReport = report,
                        vaultModules = modules,
                        requirements = report.requirements,
                        loadedAccounts = accounts,
                        sandboxLabel = "Ready"
                    )
                }

                if (autoload) {
                    if (accounts.isNotEmpty()) {
                        val cfg = _uiState.value.sandboxConfig
                        val targetRegion = overrides.defaultRegionOverride.ifBlank { cfg.region }
                        val targetGuild = overrides.clanIdOverride.ifBlank { cfg.guildId }
                        appendLog(
                            "⚡ [--autoload] Loaded ${accounts.size} account(s) from accounts.json -> booting squads...",
                            LogSeverity.SUCCESS
                        )
                        launchBotExecution(
                            region = targetRegion,
                            botCount = accounts.size.coerceIn(1, 25),
                            guildId = targetGuild,
                            existingOnly = true,
                            autoFallback = cfg.autoFallback,
                            targetScriptName = targetScript ?: "main.py",
                            bypassEnabled = cfg.bypassEnabled
                        )
                    } else {
                        appendLog("⚠️ [--autoload] No existing accounts in accounts.json — opening setup wizard.", LogSeverity.WARNING)
                        beginInteractiveTermuxWizard()
                    }
                } else {
                    beginInteractiveTermuxWizard()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(isPreparingStart = false, startLoadingStage = "", sandboxLabel = "Ready") }
                appendLog("✖ Start preparation failed: ${e.localizedMessage ?: "Unexpected error"}", LogSeverity.ERROR)
            }
        }
    }

    fun onStopClicked() {
        wizardTargetScript = null
        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.NONE,
                wizardOptions = emptyList(),
                isPreparingStart = false,
                startLoadingStage = ""
            )
        }
        EngineRuntimeController.stopAutomation(appContext, HostRuntimeStatus.STOPPED, "Stopped")
    }

    fun onRestartClicked() {
        val state = _uiState.value
        if (!state.isAdminSession) {
            if (state.adminPolicy.maintenanceEnabled) {
                _uiState.update { it.copy(showMaintenanceDialog = true, sandboxLabel = "Maintenance") }
                return
            }
            if (state.adminPolicy.pauseRuntimeLaunches) {
                appendLog("⏸ Launches paused by Admin.", LogSeverity.WARNING)
                return
            }
            if (state.adminPolicy.vipOnlyMode && !state.isLicenseActive) {
                _uiState.update {
                    it.copy(showLicenseDialog = true, licenseError = null, pendingStartAfterUnlock = true)
                }
                appendLog("🔒 License verification required before RESTART.", LogSeverity.WARNING)
                return
            }
        }
        EngineRuntimeController.stopAutomation(
            context = appContext,
            status = HostRuntimeStatus.READY,
            label = "Setup",
            logMessage = "↻ Restarting SR GAMER OWNER background engine...",
            logSeverity = LogSeverity.ACCENT
        )
        onStartClickedInternal(null, autoload = false)
    }

    private fun beginInteractiveTermuxWizard() {
        val existingCount = _uiState.value.loadedAccounts.size
        val cfg = _uiState.value.sandboxConfig
        val autoLabel = "0 • Auto main.py (${cfg.region}/${cfg.botCount})"
        appendLog("┏━━ 01 · LAUNCH MODE ━━━━━━━━━━━━━━━━━━━━━━━━━━━━┓", LogSeverity.ACCENT)
        appendLog("┃ ◆ 0  Auto-Run main.py             (${cfg.region} • ${cfg.botCount} bots) ┃", LogSeverity.ACCENT)
        appendLog("┃ ◆ 1  Create 4 Verified Accounts   (1 BR Squad) ┃", LogSeverity.SUCCESS)
        appendLog("┃ ◆ 2  Create 8 Verified Accounts   (2 BR Squads)┃", LogSeverity.INFO)
        appendLog("┃ ◆ 3  Skip & Load Existing accounts.json ($existingCount) ┃", LogSeverity.WARNING)
        appendLog("┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛", LogSeverity.ACCENT)
        appendLog("┌─[SR24]─▸ Select option (0 / 1 / 2 / 3) :", LogSeverity.COMMAND)

        _uiState.update {
            it.copy(
                wizardStage = TermuxWizardStage.LAUNCH_MODE,
                wizardOptions = listOf(
                    WizardQuickOption("0", autoLabel),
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
            TermuxWizardStage.LAUNCH_MODE -> when (input.trim()) {
                "0" -> {
                    val overrides = VaultScriptRuntime.parseVaultOverrides(provisioner)
                    val cfg = _uiState.value.sandboxConfig
                    wizardCount = overrides.defaultBotCountOverride.takeIf { it in 1..25 } ?: cfg.botCount
                    wizardRegion = overrides.defaultRegionOverride.ifBlank { cfg.region }
                    wizardGuildId = overrides.clanIdOverride.ifBlank { cfg.guildId }
                    wizardExistingOnly = false
                    appendLog(
                        "🚀 [AUTO main.py] Region=$wizardRegion | Bots=$wizardCount | Guild=${wizardGuildId.ifBlank { "0" }} | Prefix=${overrides.nickPrefix}",
                        LogSeverity.SUCCESS
                    )
                    finishWizardAndRun()
                }
                "1" -> { wizardCount = 4; wizardExistingOnly = false; showRegionPrompt() }
                "2" -> { wizardCount = 8; wizardExistingOnly = false; showRegionPrompt() }
                "3" -> {
                    wizardCount = _uiState.value.loadedAccounts.size.coerceAtLeast(8).coerceAtMost(25)
                    wizardExistingOnly = true
                    wizardRegion = _uiState.value.sandboxConfig.region
                    showGuildPrompt()
                }
                else -> appendLog("▲ Invalid choice! Enter 0, 1, 2, or 3.", LogSeverity.WARNING)
            }
            TermuxWizardStage.SERVER_REGION -> when (input.trim()) {
                "1", "BD", "bd" -> { wizardRegion = "BD"; showGuildPrompt() }
                "2", "IND", "ind", "IN", "in" -> { wizardRegion = "IND"; showGuildPrompt() }
                else -> appendLog("▲ Please enter 1 (BD) or 2 (IND).", LogSeverity.WARNING)
            }
            TermuxWizardStage.GUILD_ID -> {
                val cleaned = input.trim()
                if (cleaned == "0" || cleaned.equals("skip", ignoreCase = true) || cleaned.all { it.isDigit() }) {
                    wizardGuildId = if (cleaned.equals("skip", ignoreCase = true) || cleaned.isEmpty()) "0" else cleaned
                    finishWizardAndRun()
                } else {
                    appendLog("▲ Guild ID must contain numbers only (or 0 to skip).", LogSeverity.WARNING)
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
                wizardOptions = listOf(WizardQuickOption("1", "1 • BD Server"), WizardQuickOption("2", "2 • IND Server"))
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
                wizardOptions = listOf(WizardQuickOption(defaultGuild, "Join $defaultGuild"), WizardQuickOption("0", "0 • Skip"))
            )
        }
    }

    private fun finishWizardAndRun() {
        _uiState.update { it.copy(wizardStage = TermuxWizardStage.NONE, wizardOptions = emptyList()) }
        val cfg = _uiState.value.sandboxConfig
        viewModelScope.launch {
            val updatedCfg = cfg.copy(
                region = wizardRegion,
                botCount = wizardCount,
                guildId = wizardGuildId
            )
            prefs.saveSandboxConfig(updatedCfg)
            if (currentAuthUid != null) firestoreRepo.saveUserConfig(updatedCfg)
        }
        val targetScript = wizardTargetScript
        wizardTargetScript = null
        launchBotExecution(
            region = wizardRegion,
            botCount = wizardCount,
            guildId = wizardGuildId,
            existingOnly = wizardExistingOnly,
            autoFallback = cfg.autoFallback,
            targetScriptName = targetScript,
            bypassEnabled = cfg.bypassEnabled
        )
    }

    private fun clearConsole() {
        EngineRuntimeController.clearLogs()
        _uiState.update { it.copy(wizardStage = TermuxWizardStage.NONE, wizardOptions = emptyList()) }
    }

    private fun runCliModule(fileName: String) {
        val state = _uiState.value
        if (!state.effectiveUnlocked) {
            _uiState.update { it.copy(showLicenseDialog = true, licenseError = null, pendingStartAfterUnlock = false) }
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
        autoFallback: Boolean,
        targetScriptName: String? = null,
        bypassEnabled: Boolean = true,
        extraAiPackages: List<String> = emptyList()
    ) {
        FirebaseManager.logEvent(appContext, "engine_started", mapOf("region" to region, "bot_count" to botCount.toString()))
        EngineRuntimeController.startAutomation(
            context = appContext,
            region = region,
            botCount = botCount,
            guildId = guildId,
            existingOnly = existingOnly,
            autoFallback = autoFallback,
            targetScriptName = targetScriptName,
            bypassEnabled = bypassEnabled,
            extraAiPackages = extraAiPackages
        )
    }

    fun toggleBypassMode(enabled: Boolean) {
        viewModelScope.launch {
            val updated = _uiState.value.sandboxConfig.copy(bypassEnabled = enabled)
            prefs.saveSandboxConfig(updated)
            _uiState.update { it.copy(sandboxConfig = updated) }
            appendLog(
                if (enabled) "🛡️ Anti-Ban Bypass -> ON (SafePlay + Jitter + Homor)"
                else "⚠️ Anti-Ban Bypass -> OFF (Standard direct mode)",
                if (enabled) LogSeverity.SUCCESS else LogSeverity.WARNING
            )
        }
    }

    private suspend fun syncWorkspaceRequirements() {
        val report = provisioner.provisionWorkspace()
        val modules = provisioner.listVaultModules()
        _uiState.update {
            it.copy(
                workspaceReport = report,
                vaultModules = modules,
                requirements = report.requirements
            )
        }
    }

    fun openLicenseDialog() {
        _uiState.update { it.copy(showLicenseDialog = true, licenseError = null, pendingStartAfterUnlock = false) }
    }

    fun dismissLicenseDialog() {
        _uiState.update { it.copy(showLicenseDialog = false, licenseError = null, pendingStartAfterUnlock = false) }
    }

    fun verifyLicenseKey(rawKey: String, startOnSuccess: Boolean = _uiState.value.pendingStartAfterUnlock) {
        viewModelScope.launch {
            val state = _uiState.value
            val blockedSet = state.blockedDevices.map { it.shieldId.uppercase() }.toSet()
            when (val result = licenseManager.verifyAndActivateKey(rawKey, blockedShieldIds = blockedSet)) {
                is LicenseValidationResult.Valid -> {
                    _uiState.update {
                        it.copy(
                            activeLicense = result.key,
                            entryStage = AppEntryStage.CONSOLE,
                            showLicenseDialog = false,
                            licenseError = null,
                            pendingStartAfterUnlock = false
                        )
                    }
                    coordinator.reportDevicePresence(state.currentDeviceId, state.deviceShieldId, result.key)
                    val rem = LicenseManager.formatCountdown(result.key.remainingMs(System.currentTimeMillis()))
                    FirebaseManager.logEvent(appContext, "license_verified", mapOf("devices" to "${result.key.boundDevices.size}/${result.key.maxDevices}"))
                    appendLog("🔑 License verified (${result.key.boundDevices.size}/${result.key.maxDevices} dev • $rem left)", LogSeverity.SUCCESS)
                    if (startOnSuccess) beginInteractiveTermuxWizard()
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
            EngineRuntimeController.stopAutomation(appContext, HostRuntimeStatus.READY, "Ready", "🔒 Session locked. Key preserved until Admin deletes or resets it.", LogSeverity.WARNING)
            licenseManager.deactivateSession()
            _uiState.update { state ->
                val next = state.copy(
                    activeLicense = null,
                    wizardStage = TermuxWizardStage.NONE,
                    wizardOptions = emptyList(),
                    showLicenseDialog = false
                )
                next.copy(entryStage = resolveRequiredStage(next))
            }
        }
    }

    fun openSettings() { _uiState.update { it.copy(showSettingsDialog = true) } }
    fun dismissSettings() { _uiState.update { it.copy(showSettingsDialog = false) } }

    fun saveSandboxConfig(config: SandboxConfig) {
        viewModelScope.launch {
            prefs.saveSandboxConfig(config)
            if (currentAuthUid != null) firestoreRepo.saveUserConfig(config)
            _uiState.update { it.copy(showSettingsDialog = false) }
            appendLog(
                "⚙ Config saved: Region=${config.region} • Bots=${config.botCount} • Bypass=${if (config.bypassEnabled) "ON" else "OFF"}",
                LogSeverity.ACCENT
            )
        }
    }

    fun openAdminGate() {
        _uiState.update { it.copy(showSettingsDialog = false, showAdminGateDialog = true, adminGateError = null) }
    }

    fun dismissAdminGate() {
        _uiState.update { it.copy(showAdminGateDialog = false, adminGateError = null) }
    }

    fun submitAdminKey(input: String) {
        if (licenseManager.isValidAdminAuthorization(input)) {
            _uiState.update {
                it.copy(isAdminSession = true, showAdminGateDialog = false, adminGateError = null, showAdminPanelDialog = true)
            }
        } else {
            _uiState.update { it.copy(adminGateError = "Invalid authorization key.") }
        }
    }

    fun dismissAdminPanel() { _uiState.update { it.copy(showAdminPanelDialog = false) } }

    // --- Admin Policy, Telegram Bot & Control Center Actions ---
    fun updateAdminPolicy(updated: AdminControlPolicy) {
        viewModelScope.launch {
            saveAdminPolicyInternal(updated)
            _uiState.update { it.copy(adminFileStatusMessage = "☁ Policy saved & synced to Cloud Vault") }
        }
    }

    private suspend fun saveAdminPolicyInternal(updated: AdminControlPolicy) {
        val withStamp = updated.copy(updatedAtMs = System.currentTimeMillis())
        prefs.saveAdminPolicy(withStamp)
        rtdbRepo.saveAdminPolicy(withStamp)
        val mergedCfg = _uiState.value.sandboxConfig.copy(
            maintenanceEnabled = withStamp.maintenanceEnabled,
            telegramChannelUrl = withStamp.telegramChannelUrl,
            maintenanceMessage = withStamp.maintenanceMessage
        )
        prefs.saveSandboxConfig(mergedCfg)
        if (currentAuthUid != null) firestoreRepo.saveUserConfig(mergedCfg)
        _uiState.update { it.copy(adminPolicy = withStamp, sandboxConfig = mergedCfg) }
    }

    fun refreshAdminCloudData() {
        viewModelScope.launch {
            rtdbRepo.fetchAdminPolicy()?.let { prefs.saveAdminPolicy(it) }
            val report = provisioner.provisionWorkspace()
            val modules = provisioner.listVaultModules()
            _uiState.update {
                it.copy(
                    workspaceReport = report,
                    vaultModules = modules,
                    requirements = report.requirements,
                    isRtdbConnected = rtdbRepo.isConnected(),
                    adminFileStatusMessage = "☁ Synced live status from Firebase RTDB"
                )
            }
        }
    }

    fun verifyAndSaveBotToken(rawToken: String) {
        viewModelScope.launch {
            val (_, msg) = coordinator.verifyAndSaveBotToken(rawToken, _uiState.value.adminPolicy) { saveAdminPolicyInternal(it) }
            _uiState.update { it.copy(adminFileStatusMessage = msg) }
        }
    }

    fun toggleTelegramBotRunning(enable: Boolean) {
        viewModelScope.launch {
            val state = _uiState.value
            val msg = coordinator.setBotRunningState(
                enable = enable,
                shieldId = state.deviceShieldId,
                currentPolicy = state.adminPolicy,
                policyProvider = { _uiState.value.adminPolicy },
                savePolicy = { saveAdminPolicyInternal(it) }
            )
            _uiState.update { it.copy(adminFileStatusMessage = msg) }
        }
    }

    fun quickGenerateAndSendBotKey(targetChatId: String?) {
        viewModelScope.launch {
            val (keyCode, msg, _) = coordinator.quickGenerateAndSendBotKey(targetChatId, _uiState.value.adminPolicy)
            _uiState.update {
                it.copy(latestGeneratedKey = keyCode ?: it.latestGeneratedKey, adminFileStatusMessage = msg)
            }
        }
    }

    fun addBotAdminChatId(chatId: Long) {
        val current = _uiState.value.adminPolicy
        val nextIds = (current.adminChatIds + chatId).distinct()
        updateAdminPolicy(current.copy(adminChatIds = nextIds))
    }

    fun removeBotAdminChatId(chatId: Long) {
        val current = _uiState.value.adminPolicy
        updateAdminPolicy(current.copy(adminChatIds = current.adminChatIds.filterNot { it == chatId }))
    }

    fun sendBotAdminPanel(chatId: Long) {
        viewModelScope.launch {
            val msg = coordinator.sendAdminPanelToChat(chatId, _uiState.value.adminPolicy)
            _uiState.update { it.copy(adminFileStatusMessage = msg) }
        }
    }

    fun updateVipBanner(title: String, subtitle: String, channelUrl: String) {
        val current = _uiState.value.adminPolicy
        updateAdminPolicy(
            current.copy(
                freeDropBannerTitle = title.ifBlank { "Daily Free VIP Key Drop" },
                freeDropBannerSubtitle = subtitle.ifBlank { "Daily fresh VIP keys posted inside our Official Telegram Channel!" },
                telegramChannelUrl = channelUrl.trim()
            )
        )
    }

    fun postFreeDrop(target: String, title: String, body: String, includeKey: Boolean, devices: Int, minutes: Long, btnLabel: String, btnUrl: String) {
        viewModelScope.launch {
            val (code, msg) = coordinator.postFreeDrop(target, title, body, includeKey, devices, minutes, btnLabel, btnUrl, _uiState.value.adminPolicy)
            _uiState.update { it.copy(latestGeneratedKey = code ?: it.latestGeneratedKey, adminFileStatusMessage = msg) }
        }
    }

    fun toggleBlockDevice(shieldId: String, blocked: Boolean, reason: String) {
        viewModelScope.launch {
            val res = rtdbRepo.setDeviceBlocked(shieldId, blocked, reason)
            val msg = if (res.isSuccess) {
                if (blocked) "🚫 Blocked $shieldId" else "✅ Unblocked $shieldId"
            } else {
                "⚠️ Block update failed"
            }
            _uiState.update { it.copy(adminFileStatusMessage = msg) }
        }
    }

    fun markAlertsRead() {
        viewModelScope.launch { rtdbRepo.markAllTamperAlertsRead(_uiState.value.tamperAlerts) }
    }

    fun clearAlerts() {
        viewModelScope.launch { rtdbRepo.clearTamperAlerts() }
    }

    fun generateAdminLicenseKey(maxDevices: Int, durationMinutes: Long, note: String) {
        generateAdminLicenseKey(maxDevices, durationMinutes, note, _uiState.value.adminPolicy.keyPrefix, true)
    }

    fun generateAdminLicenseKey(maxDevices: Int, durationMinutes: Long, note: String, prefix: String, allowUserReset: Boolean) {
        viewModelScope.launch {
            val res = licenseManager.createLicenseKey(maxDevices.coerceAtLeast(1), durationMinutes.coerceAtLeast(1L), note, prefix, allowUserReset)
            res.onSuccess { outcome ->
                appendLog("🗝️ Key created: ${outcome.key.keyCode}", LogSeverity.SUCCESS)
                _uiState.update {
                    it.copy(
                        latestGeneratedKey = outcome.key.keyCode,
                        adminFileStatusMessage = if (outcome.syncedToCloud) "☁ Saved ${outcome.key.keyCode} to Firebase Cloud"
                        else "🗝️ Saved ${outcome.key.keyCode} locally"
                    )
                }
            }
        }
    }

    fun resetAdminKey(keyCode: String) {
        viewModelScope.launch {
            licenseManager.resetKey(keyCode)
            appendLog("🔄 Key $keyCode reset.", LogSeverity.ACCENT)
        }
    }

    fun toggleRevokeKey(keyCode: String, revoked: Boolean) {
        viewModelScope.launch { licenseManager.toggleRevoke(keyCode, revoked) }
    }

    fun toggleKeyResettable(keyCode: String, allowReset: Boolean) {
        viewModelScope.launch { licenseManager.toggleKeyResettable(keyCode, allowReset) }
    }

    fun deleteAdminKey(keyCode: String) {
        viewModelScope.launch { licenseManager.deleteKey(keyCode) }
    }

    fun importAdminSingleFile(uri: Uri) {
        viewModelScope.launch {
            provisioner.importSingleUri(uri).onSuccess { result ->
                val onlineCount = pushVaultFilesOnline(result.extractedFiles)
                val cloudNote = if (onlineCount > 0) " • synced $onlineCount online" else ""
                refreshVaultAfterAdminChange("Imported & encrypted ${result.extractedFiles.size} file(s)$cloudNote")
            }.onFailure { err ->
                _uiState.update { it.copy(adminFileStatusMessage = "Upload failed: ${err.localizedMessage ?: "Invalid file"}") }
            }
        }
    }

    fun importAdminZipArchive(uri: Uri) {
        viewModelScope.launch {
            provisioner.importZipUri(uri).onSuccess { result ->
                val onlineCount = pushVaultFilesOnline(result.extractedFiles)
                val cloudNote = if (onlineCount > 0) " • synced $onlineCount online" else ""
                refreshVaultAfterAdminChange("Extracted & encrypted ${result.extractedFiles.size} file(s)$cloudNote — ready to run")
            }.onFailure { err ->
                _uiState.update { it.copy(adminFileStatusMessage = "ZIP extract failed: ${err.localizedMessage ?: "Invalid archive"}") }
            }
        }
    }

    fun addCustomRequirement(pkgSpec: String) {
        viewModelScope.launch {
            val (ok, msg) = coordinator.addRequirementAndSync(pkgSpec) { pushVaultFilesOnline(it) }
            if (ok) refreshVaultAfterAdminChange(msg) else _uiState.update { it.copy(adminFileStatusMessage = msg) }
        }
    }

    fun removeCustomRequirement(pkgSpec: String) {
        viewModelScope.launch {
            val msg = coordinator.removeRequirementAndSync(pkgSpec) { pushVaultFilesOnline(it) }
            refreshVaultAfterAdminChange(msg)
        }
    }

    fun reSealVault() {
        viewModelScope.launch {
            val count = provisioner.reSealAllVaultModules()
            refreshVaultAfterAdminChange("🔐 Re-sealed & verified $count AES-256-GCM encrypted vault files")
        }
    }

    fun readAdminModuleCode(fileName: String): String = provisioner.readWorkspaceFile(fileName).orEmpty()

    fun saveAdminModuleCode(fileName: String, content: String) {
        viewModelScope.launch {
            if (provisioner.writeWorkspaceFile(fileName, content, markModified = true)) {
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
            if (provisioner.deleteWorkspaceFile(fileName)) {
                if (currentAuthUid != null) firestoreRepo.markVaultModuleDeleted(fileName)
                rtdbRepo.markVaultModuleDeleted(fileName)
                refreshVaultAfterAdminChange("Deleted $fileName from encrypted vault")
            }
        }
    }

    fun runAdminModule(fileName: String) {
        _uiState.update { it.copy(showAdminPanelDialog = false, adminFileStatusMessage = "Running $fileName...") }
        if (fileName.equals("main.py", ignoreCase = true) || fileName.equals("br_engine.py", ignoreCase = true)) {
            onStartClickedInternal(fileName)
        } else {
            EngineRuntimeController.runStandaloneVaultScript(appContext, fileName, _uiState.value.sandboxConfig)
        }
    }

    fun restoreDefaultVaultFiles() {
        viewModelScope.launch {
            val report = provisioner.restoreDefaultBundledFiles()
            val modules = provisioner.listVaultModules()
            _uiState.update {
                it.copy(
                    workspaceReport = report,
                    vaultModules = modules,
                    requirements = report.requirements,
                    adminFileStatusMessage = "Restored ${report.installedFiles.size} default encrypted modules"
                )
            }
        }
    }

    private suspend fun pushVaultFilesOnline(fileNames: List<String>): Int {
        var synced = 0
        for (name in fileNames.distinct()) {
            val content = provisioner.readWorkspaceFile(name) ?: continue
            val fsOk = if (currentAuthUid != null) firestoreRepo.upsertVaultModule(name, content).isSuccess else false
            val rtdbOk = rtdbRepo.upsertVaultModule(name, content).isSuccess
            if (fsOk || rtdbOk) synced++
        }
        return synced
    }

    private suspend fun refreshVaultAfterAdminChange(statusMessage: String) {
        val report = provisioner.provisionWorkspace()
        val modules = provisioner.listVaultModules()
        val accounts = dataRepo.loadAccounts()
        val clans = dataRepo.loadClanHistory()
        val glory = dataRepo.loadGlorySnapshot()
        val autoDepsNote = if (report.autoInstalledPackages.isNotEmpty()) {
            " • Auto-installed deps: ${report.autoInstalledPackages.joinToString()}"
        } else ""
        val combinedStatus = statusMessage + autoDepsNote
        _uiState.update {
            it.copy(
                workspaceReport = report,
                vaultModules = modules,
                requirements = report.requirements,
                loadedAccounts = accounts,
                clanHistory = clans,
                glorySnapshot = glory,
                adminFileStatusMessage = combinedStatus
            )
        }
        appendLog("📂 [VAULT UPDATE] $combinedStatus", LogSeverity.SUCCESS)
        if (report.autoInstalledPackages.isNotEmpty()) {
            appendLog(
                "📦 [AUTO-DEPS] Auto-installed missing requirement(s): ${report.autoInstalledPackages.joinToString()}",
                LogSeverity.SUCCESS
            )
        }
    }

    fun saveMaintenanceSettings(enabled: Boolean, telegramUrl: String, message: String) {
        updateAdminPolicy(
            _uiState.value.adminPolicy.copy(
                maintenanceEnabled = enabled,
                telegramChannelUrl = telegramUrl.trim(),
                maintenanceMessage = message.trim().ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE }
            )
        )
    }

    fun dismissMaintenanceDialog() { _uiState.update { it.copy(showMaintenanceDialog = false) } }

    fun openHud() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    loadedAccounts = dataRepo.loadAccounts(),
                    clanHistory = dataRepo.loadClanHistory(),
                    glorySnapshot = dataRepo.loadGlorySnapshot(),
                    showHudDialog = true
                )
            }
        }
    }

    fun dismissHud() { _uiState.update { it.copy(showHudDialog = false) } }
}
