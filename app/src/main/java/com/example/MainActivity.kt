package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.remote.FirebaseManager
import com.example.data.remote.FirestoreRepository
import com.example.data.remote.configureAppCheck
import com.example.engine.LogSeverity
import com.example.ui.AdminAuthGateDialog
import com.example.ui.AdminControlCenterScreen
import com.example.ui.LicenseVerificationDialog
import com.example.ui.LiveHudDialog
import com.example.ui.MaintenanceNoticeDialog
import com.example.ui.SettingsConfigDialog
import com.example.ui.SrSplashScreen
import com.example.ui.SrTermHostScreen
import com.example.ui.VipLicenseGateScreen
import com.example.ui.attemptAutoSignIn
import com.example.ui.onGoogleSignInClicked
import com.example.ui.signOutFromGoogle
import com.example.ui.theme.SrTermHostTheme
import com.example.viewmodel.AppEntryStage
import com.example.viewmodel.MainViewModel
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf

internal fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { authState ->
        trySend(authState.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        FirebaseManager.initialize(this)
        FirebaseManager.logEvent(this, "app_open", mapOf("entry" to "direct"))
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            SrTermHostTheme {
                AppNavigation(activity = this)
            }
        }
    }
}

@Composable
private fun AppNavigation(activity: ComponentActivity) {
    val isFirebaseAvailable = remember(activity) { FirebaseApp.getApps(activity).isNotEmpty() }
    val auth = remember(isFirebaseAvailable) {
        if (isFirebaseAvailable) runCatching { Firebase.auth }.getOrNull() else null
    }
    val authFlow = remember(auth) { auth?.authStateFlow() ?: flowOf(null) }
    val currentUser by authFlow.collectAsStateWithLifecycle(initialValue = auth?.currentUser)
    val scope = rememberCoroutineScope()
    val credentialManager = remember(activity) { CredentialManager.create(activity) }

    LaunchedEffect(isFirebaseAvailable) {
        if (isFirebaseAvailable) {
            attemptAutoSignIn(
                context = activity,
                credentialManager = credentialManager,
                onAuthSuccess = { },
                onUnauthenticated = { },
                scope = scope
            )
        }
    }

    HostScreenContent(
        activity = activity,
        currentUser = currentUser,
        credentialManager = credentialManager
    )
}

@Composable
private fun HostScreenContent(
    activity: ComponentActivity,
    currentUser: FirebaseUser?,
    credentialManager: CredentialManager
) {
    val scope = rememberCoroutineScope()
    val vm: MainViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(
                    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                )
                MainViewModel(
                    appContext = app.applicationContext,
                    firestoreRepo = FirestoreRepository(app.applicationContext),
                    initialUserId = currentUser?.uid
                )
            }
        }
    )

    LaunchedEffect(currentUser?.uid) {
        vm.updateCloudAuthUser(currentUser?.uid)
    }

    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                activity,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    if (uiState.showAdminPanelDialog) {
        AdminControlCenterScreen(
            issuedKeys = uiState.allAdminKeys,
            vaultModules = uiState.vaultModules,
            requirements = uiState.requirements,
            policy = uiState.adminPolicy,
            liveDevices = uiState.liveDevices,
            blockedDevices = uiState.blockedDevices,
            tamperAlerts = uiState.tamperAlerts,
            isBotRunning = uiState.isTgBotRunning,
            tgFailoverStatus = uiState.tgFailoverStatus,
            adminStatusMessage = uiState.adminFileStatusMessage,
            latestGeneratedKey = uiState.latestGeneratedKey,
            cloudAccountLabel = currentUser?.let { it.email ?: it.uid.take(10) },
            isCloudSignedIn = currentUser != null,
            isRtdbConnected = uiState.isRtdbConnected,
            nowMs = uiState.nowMs,
            onRefreshCloud = vm::refreshAdminCloudData,
            onSignOutAdmin = vm::signOutAdmin,
            onBackToConsole = vm::dismissAdminPanel,
            onPolicyChanged = vm::updateAdminPolicy,
            onGenerateKey = vm::generateAdminLicenseKey,
            onResetKey = vm::resetAdminKey,
            onToggleRevoke = vm::toggleRevokeKey,
            onToggleKeyResettable = vm::toggleKeyResettable,
            onDeleteKey = vm::deleteAdminKey,
            onVerifyAndSaveBotToken = vm::verifyAndSaveBotToken,
            onToggleBotRunning = { enable ->
                if (enable) ensureNotificationPermission()
                vm.toggleTelegramBotRunning(enable)
            },
            onQuickGenerateAndSendBotKey = vm::quickGenerateAndSendBotKey,
            onAddBotAdminChatId = vm::addBotAdminChatId,
            onRemoveBotAdminChatId = vm::removeBotAdminChatId,
            onSendBotAdminPanel = vm::sendBotAdminPanel,
            onPostFreeDrop = vm::postFreeDrop,
            onUpdateVipBanner = vm::updateVipBanner,
            onUploadZip = vm::importAdminZipArchive,
            onUploadFile = vm::importAdminSingleFile,
            onAddCustomRequirement = vm::addCustomRequirement,
            onRemoveRequirement = vm::removeCustomRequirement,
            onReadModuleCode = vm::readAdminModuleCode,
            onSaveModuleCode = vm::saveAdminModuleCode,
            onDeleteModule = vm::deleteAdminModule,
            onRunModule = { name ->
                ensureNotificationPermission()
                vm.runAdminModule(name)
            },
            onRestoreDefaultFiles = vm::restoreDefaultVaultFiles,
            onReSealVault = vm::reSealVault,
            onToggleBlockDevice = vm::toggleBlockDevice,
            onMarkAlertsRead = vm::markAlertsRead,
            onClearAlerts = vm::clearAlerts,
            onConnectGoogle = {
                onGoogleSignInClicked(
                    context = activity,
                    credentialManager = credentialManager,
                    onAuthSuccess = {
                        vm.appendLog("☁ Firebase Cloud Sync connected.", LogSeverity.SUCCESS)
                        Toast.makeText(activity, "Firebase Cloud Sync connected", Toast.LENGTH_SHORT).show()
                    },
                    onAuthError = { msg ->
                        vm.appendLog("⚠️ Google Cloud Sync: $msg", LogSeverity.WARNING)
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                    },
                    scope = scope
                )
            },
            onSignOutGoogle = {
                signOutFromGoogle(
                    credentialManager = credentialManager,
                    scope = scope,
                    onSignOutComplete = {
                        vm.appendLog("☁ Switched to Local Storage Mode.", LogSeverity.INFO)
                    }
                )
            }
        )
        return
    }

    when (uiState.entryStage) {
        AppEntryStage.SPLASH -> {
            SrSplashScreen()
        }
        AppEntryStage.VIP_GATE -> {
            VipLicenseGateScreen(
                deviceShieldId = uiState.deviceShieldId,
                policy = uiState.adminPolicy,
                errorMessage = uiState.licenseError,
                isSyncing = uiState.isSyncingStatus,
                isDeviceBlocked = uiState.isDeviceBlocked,
                onActivateKey = vm::onVipGateActivateInput,
                onContinueFreeConsole = vm::continueFreeToConsole,
                onSyncStatus = vm::syncCloudStatus
            )
        }
        AppEntryStage.CONSOLE -> {
            SrTermHostScreen(
                uiState = uiState,
                onStartClick = {
                    ensureNotificationPermission()
                    vm.onStartClicked()
                },
                onStopClick = vm::onStopClicked,
                onRestartClick = {
                    ensureNotificationPermission()
                    vm.onRestartClicked()
                },
                onCommandInputChange = vm::onCommandInputChange,
                onSendCommand = vm::submitCommand,
                onWizardOptionSelected = vm::onWizardOptionSelected,
                onQuickMacroSelected = vm::executeQuickMacro,
                onOpenSettings = vm::openSettings,
                onOpenAdminCenter = vm::openAdminCenterDirectly,
                onOpenLicenseDialog = vm::openLicenseDialog,
                onOpenHud = vm::openHud,
                onToggleBypass = vm::toggleBypassMode,
                onAiCheckAndStart = {
                    ensureNotificationPermission()
                    vm.runAiPreflightAndAutoStart(autoStartAfterCheck = true)
                },
                onDismissAiBanner = vm::dismissAiBanner
            )
        }
    }

    if (uiState.showLicenseDialog) {
        LicenseVerificationDialog(
            activeLicense = uiState.activeLicense,
            currentDeviceId = uiState.deviceShieldId.ifBlank { uiState.currentDeviceId },
            nowMs = uiState.nowMs,
            errorMessage = uiState.licenseError,
            onVerify = { enteredKey -> vm.verifyLicenseKey(enteredKey) },
            onLockSession = vm::lockActiveSession,
            onDismiss = vm::dismissLicenseDialog
        )
    }

    if (uiState.showSettingsDialog) {
        SettingsConfigDialog(
            currentConfig = uiState.sandboxConfig,
            installedFileCount = uiState.workspaceReport?.installedFiles?.size ?: 18,
            onSave = vm::saveSandboxConfig,
            onOpenAdminGate = vm::openAdminGate,
            onDismiss = vm::dismissSettings
        )
    }

    if (uiState.showAdminGateDialog) {
        AdminAuthGateDialog(
            errorMessage = uiState.adminGateError,
            onAuthorize = vm::submitAdminKey,
            onDismiss = vm::dismissAdminGate
        )
    }

    if (uiState.showMaintenanceDialog) {
        MaintenanceNoticeDialog(
            message = uiState.adminPolicy.maintenanceMessage,
            telegramUrl = uiState.adminPolicy.telegramChannelUrl,
            onDismiss = vm::dismissMaintenanceDialog
        )
    }

    if (uiState.showHudDialog) {
        LiveHudDialog(
            uiState = uiState,
            onDismiss = vm::dismissHud
        )
    }
}
