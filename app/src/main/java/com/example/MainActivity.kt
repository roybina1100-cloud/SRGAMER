package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.remote.FirestoreRepository
import com.example.ui.AdminAuthGateDialog
import com.example.ui.AdminPanelDialog
import com.example.ui.LicenseVerificationDialog
import com.example.ui.LiveHudDialog
import com.example.ui.MaintenanceNoticeDialog
import com.example.ui.SettingsConfigDialog
import com.example.ui.SrTermHostScreen
import com.example.ui.theme.SrTermHostTheme
import com.example.viewmodel.MainViewModel
import com.google.firebase.firestore.FirebaseFirestore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            SrTermHostTheme {
                val vm: MainViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            val app = checkNotNull(
                                this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                            )
                            val db = FirebaseFirestore.getInstance(
                                app.getString(R.string.firestore_database_id)
                            )
                            MainViewModel(
                                application = app,
                                firestoreRepo = FirestoreRepository(db)
                            )
                        }
                    }
                )
                val uiState by vm.uiState.collectAsStateWithLifecycle()
                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { /* Foreground service continues even if notification is dismissed */ }

                fun ensureNotificationPermission() {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val granted = ContextCompat.checkSelfPermission(
                            this,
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
        }
    }
}
