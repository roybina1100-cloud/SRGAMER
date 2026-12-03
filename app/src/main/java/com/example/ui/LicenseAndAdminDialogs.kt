package com.example.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.local.LicenseKeySummary
import com.example.data.local.LicenseManager
import com.example.data.local.SandboxConfig
import com.example.engine.VaultModuleInfo
import com.example.ui.theme.BorderSubtle
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonAmber
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonPink
import com.example.ui.theme.NeonRed
import com.example.ui.theme.PillAmberBg
import com.example.ui.theme.PillCyanBg
import com.example.ui.theme.PillGreenBg
import com.example.ui.theme.PillRedBg
import com.example.ui.theme.SurfaceConsole
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun LicenseVerificationDialog(
    activeLicense: LicenseKeySummary?,
    currentDeviceId: String,
    nowMs: Long,
    errorMessage: String?,
    onVerify: (String) -> Unit,
    onLockSession: () -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    var keyInput by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = SurfaceElevated,
            border = BorderStroke(1.5.dp, if (activeLicense != null) NeonGreen else NeonAmber)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (activeLicense != null) Icons.Filled.LockOpen else Icons.Filled.Key,
                        contentDescription = null,
                        tint = if (activeLicense != null) NeonGreen else NeonAmber
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.license_dialog_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.cd_close),
                            tint = TextSecondary
                        )
                    }
                }

                if (activeLicense != null && !activeLicense.isExpired(nowMs) && !activeLicense.isRevoked) {
                    val remText = LicenseManager.formatCountdown(activeLicense.remainingMs(nowMs))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = PillGreenBg,
                        border = BorderStroke(1.dp, NeonGreen)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${stringResource(R.string.license_active_banner)} • ${activeLicense.keyCode}",
                                style = MaterialTheme.typography.labelMedium,
                                color = NeonGreen
                            )
                            Text(
                                text = "${stringResource(R.string.license_remaining_label)}: $remText",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextPrimary
                            )
                            Text(
                                text = "${stringResource(R.string.license_devices_label)}: ${activeLicense.boundDevices.size}/${activeLicense.maxDevices}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onLockSession,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("lock_session_button"),
                        border = BorderStroke(1.dp, NeonRed),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonRed)
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.license_deactivate_button))
                    }
                } else {
                    Text(
                        text = stringResource(R.string.license_dialog_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }

                Text(
                    text = "${stringResource(R.string.license_device_id_label)}: $currentDeviceId",
                    style = MaterialTheme.typography.labelSmall,
                    color = NeonCyan
                )

                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it.uppercase() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("license_key_input"),
                    label = { Text(stringResource(R.string.license_input_label)) },
                    placeholder = { Text(stringResource(R.string.license_input_placeholder)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NeonCyan,
                        unfocusedBorderColor = BorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = NeonCyan
                    )
                )

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.labelMedium,
                        color = NeonRed
                    )
                }

                Button(
                    onClick = { onVerify(keyInput) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("verify_license_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonCyan,
                        contentColor = MaterialTheme.colorScheme.background
                    )
                ) {
                    Text(
                        text = stringResource(R.string.license_verify_button),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
fun AdminAuthGateDialog(
    errorMessage: String?,
    onAuthorize: (String) -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    var secretInput by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = SurfaceElevated,
            border = BorderStroke(1.5.dp, NeonPink)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Security, contentDescription = null, tint = NeonPink)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.admin_gate_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.cd_close),
                            tint = TextSecondary
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.admin_gate_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )

                OutlinedTextField(
                    value = secretInput,
                    onValueChange = { secretInput = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_gate_input"),
                    label = { Text(stringResource(R.string.admin_gate_key_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NeonPink,
                        unfocusedBorderColor = BorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        cursorColor = NeonPink
                    )
                )

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.labelMedium,
                        color = NeonRed
                    )
                }

                Button(
                    onClick = { onAuthorize(secretInput) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("admin_gate_submit"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonPink,
                        contentColor = TextPrimary
                    )
                ) {
                    Text(stringResource(R.string.admin_gate_unlock), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private enum class DurationUnit(val label: String, val multiplierMinutes: Long) {
    MINUTES("Min", 1L),
    HOURS("Hours", 60L),
    DAYS("Days", 1440L)
}

@Composable
fun AdminPanelDialog(
    issuedKeys: List<LicenseKeySummary>,
    vaultModules: List<VaultModuleInfo>,
    adminFileStatusMessage: String?,
    cloudAccountLabel: String?,
    isCloudSignedIn: Boolean,
    currentConfig: SandboxConfig,
    nowMs: Long,
    onGenerateKey: (maxDevices: Int, durationMinutes: Long, note: String) -> Unit,
    onResetKey: (String) -> Unit,
    onToggleRevoke: (String, Boolean) -> Unit,
    onDeleteKey: (String) -> Unit,
    onUploadZip: (Uri) -> Unit,
    onUploadFile: (Uri) -> Unit,
    onReadModuleCode: (String) -> String,
    onSaveModuleCode: (String, String) -> Unit,
    onDeleteModule: (String) -> Unit,
    onRunModule: (String) -> Unit,
    onRestoreDefaultFiles: () -> Unit,
    onSaveMaintenanceSettings: (enabled: Boolean, telegramUrl: String, message: String) -> Unit,
    onConnectGoogle: () -> Unit,
    onSignOut: () -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var adminTab by remember { mutableIntStateOf(0) } // 0 = Keys, 1 = Files & ZIP, 2 = Maintenance
    var editingModuleName by remember { mutableStateOf<String?>(null) }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onUploadZip(uri)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onUploadFile(uri)
    }

    var selectedDevicePreset by remember { mutableIntStateOf(1) } // 1, 2, 5, 10, or -1 for custom
    var customDevicesText by remember { mutableStateOf("1") }

    var selectedDurationPreset by remember { mutableIntStateOf(60) } // 1, 5, 60, 1440, 10080, or -1 for custom
    var customDurationText by remember { mutableStateOf("1") }
    var customUnit by remember { mutableStateOf(DurationUnit.MINUTES) }

    var noteText by remember { mutableStateOf("") }

    val resolvedDevices = if (selectedDevicePreset > 0) {
        selectedDevicePreset
    } else {
        (customDevicesText.toIntOrNull() ?: 1).coerceAtLeast(1)
    }

    val resolvedMinutes = if (selectedDurationPreset > 0) {
        selectedDurationPreset.toLong()
    } else {
        val raw = (customDurationText.toLongOrNull() ?: 1L).coerceAtLeast(1L)
        raw * customUnit.multiplierMinutes
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 680.dp),
            shape = RoundedCornerShape(22.dp),
            color = SurfaceElevated,
            border = BorderStroke(1.5.dp, NeonCyan)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Security, contentDescription = null, tint = NeonPink)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.admin_panel_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.cd_close),
                            tint = TextSecondary
                        )
                    }
                }

                // Cloud Sync status strip + optional Google Connect / Sign-Out
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = SurfaceConsole,
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isCloudSignedIn) {
                            Text(
                                text = "☁ Firebase Synced • ${cloudAccountLabel.orEmpty()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonGreen,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(onClick = onSignOut)
                                    .testTag("admin_sign_out_button"),
                                shape = RoundedCornerShape(6.dp),
                                color = PillRedBg,
                                border = BorderStroke(1.dp, NeonRed.copy(alpha = 0.65f))
                            ) {
                                Text(
                                    text = stringResource(R.string.auth_sign_out),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NeonRed,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        } else {
                            Text(
                                text = "☁ ${stringResource(R.string.auth_local_mode)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonAmber,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(onClick = onConnectGoogle)
                                    .testTag("admin_connect_google_button"),
                                shape = RoundedCornerShape(6.dp),
                                color = PillCyanBg,
                                border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.7f))
                            ) {
                                Text(
                                    text = stringResource(R.string.auth_connect_google),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NeonCyan,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                // Admin Section Tabs: Keys | Files | Maintenance (always visible without horizontal scroll)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SelectorChip(
                        label = stringResource(R.string.admin_tab_keys),
                        selected = adminTab == 0,
                        onClick = { adminTab = 0 },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("admin_tab_keys")
                    )
                    SelectorChip(
                        label = stringResource(R.string.admin_tab_files),
                        selected = adminTab == 1,
                        onClick = { adminTab = 1 },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("admin_tab_files")
                    )
                    SelectorChip(
                        label = stringResource(R.string.admin_tab_maintenance),
                        selected = adminTab == 2,
                        onClick = { adminTab = 2 },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("admin_tab_maintenance")
                    )
                }

                if (adminTab == 2) {
                    AdminMaintenanceTab(
                        currentConfig = currentConfig,
                        onSaveMaintenance = { enabled, url, msg ->
                            onSaveMaintenanceSettings(enabled, url, msg)
                            Toast.makeText(
                                context,
                                context.getString(R.string.maintenance_saved_toast),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                } else if (adminTab == 1) {
                    AdminVaultFilesTab(
                        vaultModules = vaultModules,
                        statusMessage = adminFileStatusMessage,
                        onUploadZipClick = {
                            zipPicker.launch(arrayOf("*/*"))
                        },
                        onUploadFileClick = {
                            filePicker.launch(arrayOf("*/*"))
                        },
                        onRunModule = { fileName ->
                            onRunModule(fileName)
                            Toast.makeText(
                                context,
                                "Running $fileName",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onEditModule = { fileName -> editingModuleName = fileName },
                        onDeleteModule = { fileName ->
                            onDeleteModule(fileName)
                            Toast.makeText(
                                context,
                                "Deleted $fileName",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onRestoreDefaults = onRestoreDefaultFiles
                    )
                } else {

                // Max Devices Selector (Min 1 or Custom)
                Text(
                    text = stringResource(R.string.admin_max_devices_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = NeonCyan
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(1 to "1 Dev", 2 to "2 Dev", 5 to "5 Dev", 10 to "10 Dev", -1 to "Custom").forEach { (value, label) ->
                        SelectorChip(
                            label = label,
                            selected = selectedDevicePreset == value,
                            onClick = { selectedDevicePreset = value }
                        )
                    }
                }
                if (selectedDevicePreset == -1) {
                    OutlinedTextField(
                        value = customDevicesText,
                        onValueChange = { txt -> customDevicesText = txt.filter { it.isDigit() } },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_custom_devices_input"),
                        label = { Text(stringResource(R.string.admin_custom_devices_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = NeonCyan,
                            unfocusedBorderColor = BorderSubtle,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }

                // Expiry Duration Selector (Min 1 Min or Custom)
                Text(
                    text = stringResource(R.string.admin_expiry_duration_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = NeonCyan
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        1 to "1 Min",
                        5 to "5 Min",
                        60 to "1 Hr",
                        1440 to "1 Day",
                        10080 to "7 Days",
                        -1 to "Custom"
                    ).forEach { (mins, label) ->
                        SelectorChip(
                            label = label,
                            selected = selectedDurationPreset == mins,
                            onClick = { selectedDurationPreset = mins }
                        )
                    }
                }
                if (selectedDurationPreset == -1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = customDurationText,
                            onValueChange = { txt -> customDurationText = txt.filter { it.isDigit() } },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("admin_custom_duration_input"),
                            label = { Text(stringResource(R.string.admin_custom_duration_hint)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = NeonCyan,
                                unfocusedBorderColor = BorderSubtle,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            )
                        )
                        DurationUnit.entries.forEach { unit ->
                            SelectorChip(
                                label = unit.label,
                                selected = customUnit == unit,
                                onClick = { customUnit = unit }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.admin_note_label)) },
                    placeholder = { Text(stringResource(R.string.admin_note_hint)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NeonCyan,
                        unfocusedBorderColor = BorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    )
                )

                Button(
                    onClick = {
                        onGenerateKey(resolvedDevices, resolvedMinutes, noteText)
                        noteText = ""
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("admin_generate_key_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonGreen,
                        contentColor = MaterialTheme.colorScheme.background
                    )
                ) {
                    Text(
                        text = "${stringResource(R.string.admin_generate_button)} ($resolvedDevices dev • ${LicenseManager.formatDurationCompact(resolvedMinutes)})",
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(color = BorderSubtle)

                Text(
                    text = "${stringResource(R.string.admin_issued_keys_title)} (${issuedKeys.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary
                )

                LazyColumn(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(min = 120.dp, max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (issuedKeys.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.admin_no_keys),
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary
                            )
                        }
                    } else {
                        items(issuedKeys, key = { it.keyCode }) { item ->
                            AdminKeyCard(
                                item = item,
                                nowMs = nowMs,
                                onCopy = {
                                    clipboard.setText(AnnotatedString(item.keyCode))
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.admin_key_copied),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onReset = {
                                    onResetKey(item.keyCode)
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.admin_key_reset_done),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onToggleRevoke = { onToggleRevoke(item.keyCode, !item.isRevoked) },
                                onDelete = { onDeleteKey(item.keyCode) }
                            )
                        }
                    }
                }
                }
            }
        }
    }

    val moduleToEdit = editingModuleName
    if (moduleToEdit != null) {
        EditModuleCodeDialog(
            fileName = moduleToEdit,
            initialCode = remember(moduleToEdit) { onReadModuleCode(moduleToEdit) },
            onSave = { updated ->
                onSaveModuleCode(moduleToEdit, updated)
                editingModuleName = null
            },
            onDismiss = { editingModuleName = null }
        )
    }
}

@Composable
private fun AdminVaultFilesTab(
    vaultModules: List<VaultModuleInfo>,
    statusMessage: String?,
    onUploadZipClick: () -> Unit,
    onUploadFileClick: () -> Unit,
    onRunModule: (String) -> Unit,
    onEditModule: (String) -> Unit,
    onDeleteModule: (String) -> Unit,
    onRestoreDefaults: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onUploadZipClick,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("admin_upload_zip_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonCyan,
                    contentColor = MaterialTheme.colorScheme.background
                )
            ) {
                Icon(Icons.Filled.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.admin_upload_zip), fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = onUploadFileClick,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("admin_upload_file_button"),
                border = BorderStroke(1.dp, NeonGreen),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonGreen)
            ) {
                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.admin_upload_file), fontWeight = FontWeight.Bold)
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PillGreenBg,
                border = BorderStroke(1.dp, NeonGreen.copy(alpha = 0.6f))
            ) {
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = NeonGreen,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp, max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(vaultModules, key = { it.fileName }) { mod ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = SurfaceConsole,
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Filled.Code,
                            contentDescription = null,
                            tint = if (mod.isModified) NeonAmber else NeonCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mod.fileName,
                                style = MaterialTheme.typography.labelMedium,
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${mod.sizeBytes} B • ${if (mod.isModified) "CUSTOM / ZIP" else "ENCRYPTED"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (mod.isModified) NeonAmber else TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (mod.fileName.endsWith(".py", ignoreCase = true) ||
                            mod.fileName.endsWith(".json", ignoreCase = true) ||
                            mod.fileName.endsWith(".txt", ignoreCase = true) ||
                            mod.fileName.endsWith(".cfg", ignoreCase = true) ||
                            mod.fileName.endsWith(".ini", ignoreCase = true)
                        ) {
                            IconButton(
                                onClick = { onRunModule(mod.fileName) },
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("admin_run_module_${mod.fileName}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = stringResource(R.string.cd_run_module),
                                    tint = NeonGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onEditModule(mod.fileName) }
                                .testTag("admin_edit_module_${mod.fileName}"),
                            shape = RoundedCornerShape(6.dp),
                            color = PillCyanBg,
                            border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.6f))
                        ) {
                            Text(
                                text = "Edit",
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonCyan,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                            )
                        }
                        IconButton(
                            onClick = { onDeleteModule(mod.fileName) },
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("admin_delete_module_${mod.fileName}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.cd_delete_module),
                                tint = NeonRed,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = onRestoreDefaults,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("admin_restore_defaults_button"),
            border = BorderStroke(1.dp, BorderSubtle),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary)
        ) {
            Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.admin_restore_defaults))
        }
    }
}

@Composable
private fun EditModuleCodeDialog(
    fileName: String,
    initialCode: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    var codeText by remember(fileName) { mutableStateOf(initialCode) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 640.dp),
            shape = RoundedCornerShape(20.dp),
            color = SurfaceElevated,
            border = BorderStroke(1.5.dp, NeonCyan)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${stringResource(R.string.admin_edit_code_title)}: $fileName",
                        style = MaterialTheme.typography.titleSmall,
                        color = NeonCyan,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cd_close), tint = TextSecondary)
                    }
                }

                OutlinedTextField(
                    value = codeText,
                    onValueChange = { codeText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 240.dp, max = 430.dp)
                        .testTag("admin_code_editor_input"),
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        color = TextPrimary
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NeonCyan,
                        unfocusedBorderColor = BorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    )
                )

                Button(
                    onClick = { onSave(codeText) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("admin_save_code_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonGreen,
                        contentColor = MaterialTheme.colorScheme.background
                    )
                ) {
                    Text(stringResource(R.string.admin_save_code), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun AdminMaintenanceTab(
    currentConfig: SandboxConfig,
    onSaveMaintenance: (enabled: Boolean, telegramUrl: String, message: String) -> Unit
) {
    var enabled by remember(currentConfig.maintenanceEnabled) {
        mutableStateOf(currentConfig.maintenanceEnabled)
    }
    var telegramUrl by remember(currentConfig.telegramChannelUrl) {
        mutableStateOf(currentConfig.telegramChannelUrl)
    }
    var maintenanceMsg by remember(currentConfig.maintenanceMessage) {
        mutableStateOf(currentConfig.maintenanceMessage)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = if (enabled) PillRedBg else PillGreenBg,
            border = BorderStroke(1.dp, if (enabled) NeonRed else NeonGreen)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.admin_maintenance_toggle_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = TextPrimary
                    )
                    Text(
                        text = stringResource(R.string.admin_maintenance_toggle_desc),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                    modifier = Modifier.testTag("admin_maintenance_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = NeonRed,
                        checkedTrackColor = PillRedBg,
                        uncheckedThumbColor = NeonGreen,
                        uncheckedTrackColor = PillGreenBg
                    )
                )
            }
        }

        OutlinedTextField(
            value = telegramUrl,
            onValueChange = { telegramUrl = it.trim() },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_telegram_url_input"),
            label = { Text(stringResource(R.string.admin_telegram_url_label)) },
            placeholder = { Text(stringResource(R.string.admin_telegram_url_hint)) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = NeonCyan,
                unfocusedBorderColor = BorderSubtle,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary
            )
        )

        OutlinedTextField(
            value = maintenanceMsg,
            onValueChange = { maintenanceMsg = it },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_maintenance_message_input"),
            label = { Text(stringResource(R.string.admin_maintenance_msg_label)) },
            minLines = 2,
            maxLines = 4,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = NeonCyan,
                unfocusedBorderColor = BorderSubtle,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary
            )
        )

        Button(
            onClick = { onSaveMaintenance(enabled, telegramUrl, maintenanceMsg) },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("admin_save_maintenance_button"),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (enabled) NeonAmber else NeonCyan,
                contentColor = MaterialTheme.colorScheme.background
            )
        ) {
            Text(stringResource(R.string.admin_save_maintenance), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun MaintenanceNoticeDialog(
    message: String,
    telegramUrl: String,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    val context = LocalContext.current
    val normalizedLink = remember(telegramUrl) { SandboxConfig.normalizeTelegramUrl(telegramUrl) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = SurfaceElevated,
            border = BorderStroke(1.5.dp, NeonAmber)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Build, contentDescription = null, tint = NeonAmber)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.maintenance_dialog_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = NeonAmber,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.cd_close),
                            tint = TextSecondary
                        )
                    }
                }

                Text(
                    text = message.ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE },
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary
                )

                if (normalizedLink.isNotBlank()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = SurfaceConsole,
                        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = normalizedLink,
                            style = MaterialTheme.typography.labelMedium,
                            color = NeonCyan,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                Button(
                    onClick = {
                        if (normalizedLink.isBlank()) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.maintenance_no_link_toast),
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            val opened = runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalizedLink)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                                true
                            }.getOrDefault(false)
                            if (!opened) {
                                Toast.makeText(
                                    context,
                                    normalizedLink,
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("maintenance_join_telegram_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonCyan,
                        contentColor = MaterialTheme.colorScheme.background
                    )
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.maintenance_join_telegram), fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("maintenance_close_button"),
                    border = BorderStroke(1.dp, BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary)
                ) {
                    Text(stringResource(R.string.maintenance_close))
                }
            }
        }
    }
}

@Composable
private fun AdminKeyCard(
    item: LicenseKeySummary,
    nowMs: Long,
    onCopy: () -> Unit,
    onReset: () -> Unit,
    onToggleRevoke: () -> Unit,
    onDelete: () -> Unit
) {
    val expired = item.isExpired(nowMs)
    val statusText = when {
        item.isRevoked -> "REVOKED"
        expired -> "EXPIRED"
        item.firstActivatedAtMs != null -> "ACTIVE (${LicenseManager.formatCountdown(item.remainingMs(nowMs))})"
        else -> "READY (${LicenseManager.formatDurationCompact(item.durationMinutes)})"
    }
    val statusColor = when {
        item.isRevoked || expired -> NeonRed
        item.firstActivatedAtMs != null -> NeonGreen
        else -> NeonCyan
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = SurfaceConsole,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.keyCode,
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onCopy, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Filled.ContentCopy,
                        contentDescription = stringResource(R.string.cd_copy),
                        tint = NeonCyan,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.cd_delete),
                        tint = NeonRed,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "$statusText • ${item.boundDevices.size}/${item.maxDevices} dev",
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onReset)
                            .testTag("admin_reset_key_${item.keyCode}"),
                        shape = RoundedCornerShape(6.dp),
                        color = PillCyanBg,
                        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = stringResource(R.string.admin_reset_button),
                            style = MaterialTheme.typography.labelSmall,
                            color = NeonCyan,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onToggleRevoke),
                        shape = RoundedCornerShape(6.dp),
                        color = if (item.isRevoked) PillGreenBg else PillAmberBg,
                        border = BorderStroke(1.dp, (if (item.isRevoked) NeonGreen else NeonAmber).copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = if (item.isRevoked) "Restore" else "Revoke",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (item.isRevoked) NeonGreen else NeonAmber,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            if (item.note.isNotBlank()) {
                Text(
                    text = item.note,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }
        }
    }
}

@Composable
fun SelectorChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(36.dp)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = if (selected) PillCyanBg else SurfaceConsole,
        border = BorderStroke(1.dp, if (selected) NeonCyan else BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) NeonCyan else TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
