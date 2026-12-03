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
import com.example.data.remote.FirestoreRepository
import com.example.engine.LogSeverity
import com.example.ui.AdminAuthGateDialog
import com.example.ui.AdminPanelDialog
import com.example.ui.LicenseVerificationDialog
import com.example.ui.LiveHudDialog
import com.example.ui.MaintenanceNoticeDialog
import com.example.ui.SettingsConfigDialog
import com.example.ui.SrTermHostScreen
import com.example.ui.attemptAutoSignIn
import com.example.ui.onGoogleSignInClicked
import com.example.ui.signOutFromGoogle
import com.example.ui.theme.SrTermHostTheme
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

    // Attempt silent Google session restore without blocking launch
    LaunchedEffect(isFirebaseAvailable) {
        if (isFirebaseAvailable) {
            attemptAutoSignIn(
                context = activity,
                credentialManager = credentialManager,
                onAuthSuccess = { /* authStateFlow updates automatically */ },
                onUnauthenticated = { /* Run cleanly in direct no-signup guest/local mode */ },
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
    ) { /* Foreground service continues even if notification is dismissed */ }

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
        onOpenSettings = vm::openSettings,
        onOpenLicenseDialog = vm::openLicenseDialog,
        onOpenHud = vm::openHud
    )

    if (uiState.showLicenseDialog) {
        LicenseVerificationDialog(
            activeLicense = uiState.activeLicense,
            currentDeviceId = uiState.currentDeviceId,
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

    if (uiState.showAdminPanelDialog) {
        AdminPanelDialog(
            issuedKeys = uiState.allAdminKeys,
            vaultModules = uiState.vaultModules,
            adminFileStatusMessage = uiState.adminFileStatusMessage,
            cloudAccountLabel = currentUser?.let { it.email ?: it.uid.take(10) },
            isCloudSignedIn = currentUser != null,
            currentConfig = uiState.sandboxConfig,
            nowMs = uiState.nowMs,
            onGenerateKey = vm::generateAdminLicenseKey,
            onResetKey = vm::resetAdminKey,
            onToggleRevoke = vm::toggleRevokeKey,
            onDeleteKey = vm::deleteAdminKey,
            onUploadZip = vm::importAdminZipArchive,
            onUploadFile = vm::importAdminSingleFile,
            onReadModuleCode = vm::readAdminModuleCode,
            onSaveModuleCode = vm::saveAdminModuleCode,
            onDeleteModule = vm::deleteAdminModule,
            onRunModule = vm::runAdminModule,
            onRestoreDefaultFiles = vm::restoreDefaultVaultFiles,
            onSaveMaintenanceSettings = vm::saveMaintenanceSettings,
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
            onSignOut = {
                signOutFromGoogle(
                    credentialManager = credentialManager,
                    scope = scope,
                    onSignOutComplete = {
                        vm.appendLog("☁ Switched to Local Storage Mode.", LogSeverity.INFO)
                    }
                )
            },
            onDismiss = vm::dismissAdminPanel
        )
    }

    if (uiState.showMaintenanceDialog) {
        MaintenanceNoticeDialog(
            message = uiState.sandboxConfig.maintenanceMessage,
            telegramUrl = uiState.sandboxConfig.telegramChannelUrl,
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
