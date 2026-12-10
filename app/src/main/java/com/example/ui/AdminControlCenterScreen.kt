package com.example.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SmartToy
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.local.LicenseKeySummary
import com.example.data.local.LicenseManager
import com.example.data.remote.AdminControlPolicy
import com.example.data.remote.BlockedDeviceRecord
import com.example.data.remote.DevicePresenceInfo
import com.example.data.remote.TamperAlertRecord
import com.example.engine.RequirementStatus
import com.example.engine.VaultModuleInfo
import com.example.ui.theme.BorderSubtle
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonAmber
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonRed
import com.example.ui.theme.OwnerCanvasBg
import com.example.ui.theme.OwnerCardBg
import com.example.ui.theme.PillAmberBg
import com.example.ui.theme.PillCyanBg
import com.example.ui.theme.PillGreenBg
import com.example.ui.theme.SurfaceConsole
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VipGold

private data class AdminTabItem(
    val id: Int,
    val labelRes: Int,
    val icon: ImageVector,
    val tag: String
)

private val ADMIN_TABS = listOf(
    AdminTabItem(0, R.string.admin_tab_overview, Icons.Filled.Dashboard, "admin_tab_overview"),
    AdminTabItem(1, R.string.admin_tab_keys, Icons.Filled.Key, "admin_tab_keys"),
    AdminTabItem(2, R.string.admin_tab_tg_bot, Icons.Filled.SmartToy, "admin_tab_tg_bot"),
    AdminTabItem(3, R.string.admin_tab_files, Icons.Filled.Lock, "admin_tab_files"),
    AdminTabItem(4, R.string.admin_tab_free_post, Icons.Filled.Campaign, "admin_tab_free_post"),
    AdminTabItem(5, R.string.admin_tab_devices, Icons.Filled.Devices, "admin_tab_devices"),
    AdminTabItem(6, R.string.admin_tab_security, Icons.Filled.Shield, "admin_tab_security"),
    AdminTabItem(7, R.string.admin_tab_studio, Icons.Filled.Palette, "admin_tab_studio")
)

private enum class AdminDurationUnit(val label: String, val multiplierMinutes: Long) {
    MINUTES("Min", 1L),
    HOURS("Hours", 60L),
    DAYS("Days", 1440L)
}

@Composable
fun AdminControlCenterScreen(
    issuedKeys: List<LicenseKeySummary>,
    vaultModules: List<VaultModuleInfo>,
    requirements: List<RequirementStatus>,
    policy: AdminControlPolicy,
    liveDevices: List<DevicePresenceInfo>,
    blockedDevices: List<BlockedDeviceRecord>,
    tamperAlerts: List<TamperAlertRecord>,
    isBotRunning: Boolean,
    tgFailoverStatus: String,
    adminStatusMessage: String?,
    latestGeneratedKey: String?,
    cloudAccountLabel: String?,
    isCloudSignedIn: Boolean,
    isRtdbConnected: Boolean,
    nowMs: Long,
    onRefreshCloud: () -> Unit,
    onSignOutAdmin: () -> Unit,
    onBackToConsole: () -> Unit,
    onPolicyChanged: (AdminControlPolicy) -> Unit,
    onGenerateKey: (maxDevices: Int, durationMinutes: Long, note: String, prefix: String, allowUserReset: Boolean) -> Unit,
    onResetKey: (String) -> Unit,
    onToggleRevoke: (String, Boolean) -> Unit,
    onToggleKeyResettable: (String, Boolean) -> Unit,
    onDeleteKey: (String) -> Unit,
    onVerifyAndSaveBotToken: (String) -> Unit,
    onToggleBotRunning: (Boolean) -> Unit,
    onQuickGenerateAndSendBotKey: (String?) -> Unit,
    onAddBotAdminChatId: (Long) -> Unit,
    onRemoveBotAdminChatId: (Long) -> Unit,
    onSendBotAdminPanel: (Long) -> Unit,
    onPostFreeDrop: (String, String, String, Boolean, Int, Long, String, String) -> Unit,
    onUpdateVipBanner: (String, String, String) -> Unit,
    onUploadZip: (Uri) -> Unit,
    onUploadFile: (Uri) -> Unit,
    onAddCustomRequirement: (String) -> Unit,
    onRemoveRequirement: (String) -> Unit,
    onReadModuleCode: (String) -> String,
    onSaveModuleCode: (String, String) -> Unit,
    onDeleteModule: (String) -> Unit,
    onRunModule: (String) -> Unit,
    onRestoreDefaultFiles: () -> Unit,
    onReSealVault: () -> Unit,
    onToggleBlockDevice: (String, Boolean, String) -> Unit,
    onMarkAlertsRead: () -> Unit,
    onClearAlerts: () -> Unit,
    onConnectGoogle: () -> Unit,
    onSignOutGoogle: () -> Unit
) {
    BackHandler(onBack = onBackToConsole)
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var fxGlowEnabled by remember { mutableStateOf(true) }
    var editingModuleName by remember { mutableStateOf<String?>(null) }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onUploadZip(uri)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onUploadFile(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OwnerCanvasBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Header matching Screenshots 2, 3, 4, 5
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBackToConsole,
                modifier = Modifier.testTag("admin_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = TextPrimary
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.admin_center_title),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        letterSpacing = 1.sp
                    ),
                    color = NeonCyan,
                    maxLines = 2
                )
                Text(
                    text = stringResource(R.string.admin_center_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }

            IconButton(
                onClick = { fxGlowEnabled = !fxGlowEnabled },
                modifier = Modifier.testTag("admin_fx_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = stringResource(R.string.cd_fx_toggle),
                    tint = if (fxGlowEnabled) VipGold else TextSecondary
                )
            }

            IconButton(
                onClick = onRefreshCloud,
                modifier = Modifier.testTag("admin_refresh_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.cd_sync_status),
                    tint = VipGold
                )
            }

            Text(
                text = stringResource(R.string.admin_sign_out_btn),
                style = MaterialTheme.typography.labelMedium,
                color = NeonRed,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onSignOutAdmin)
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .testTag("admin_sign_out_top_btn")
            )
        }

        // Scrollable Horizontal Icon+Label Tab Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ADMIN_TABS.forEach { tab ->
                val isSelected = selectedTab == tab.id
                Column(
                    modifier = Modifier
                        .width(92.dp)
                        .clickable { selectedTab = tab.id }
                        .padding(top = 8.dp)
                        .testTag(tab.tag),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = stringResource(tab.labelRes),
                        tint = NeonCyan.copy(alpha = if (isSelected) 1f else 0.72f),
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(tab.labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = NeonCyan.copy(alpha = if (isSelected) 1f else 0.75f),
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .background(if (isSelected) NeonCyan else BorderSubtle.copy(alpha = 0.25f))
                    )
                }
            }
        }

        HorizontalDivider(color = BorderSubtle, thickness = 1.dp)

        // Scrollable Tab Content
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (selectedTab) {
                0 -> AdminOverviewTab(
                    issuedKeys = issuedKeys,
                    liveDevices = liveDevices,
                    blockedDevices = blockedDevices,
                    tamperAlerts = tamperAlerts,
                    policy = policy,
                    nowMs = nowMs,
                    onPolicyChanged = onPolicyChanged
                )
                1 -> AdminKeysTab(
                    issuedKeys = issuedKeys,
                    defaultPrefix = policy.keyPrefix,
                    nowMs = nowMs,
                    onGenerateKey = onGenerateKey,
                    onResetKey = onResetKey,
                    onToggleRevoke = onToggleRevoke,
                    onToggleKeyResettable = onToggleKeyResettable,
                    onDeleteKey = onDeleteKey
                )
                2 -> AdminTgBotTab(
                    policy = policy,
                    isBotRunning = isBotRunning,
                    failoverStatus = tgFailoverStatus,
                    botStatusMessage = adminStatusMessage,
                    latestGeneratedKey = latestGeneratedKey,
                    onVerifyAndSaveToken = onVerifyAndSaveBotToken,
                    onToggleBotRunning = onToggleBotRunning,
                    onPolicyChanged = onPolicyChanged,
                    onQuickGenerateAndSend = onQuickGenerateAndSendBotKey,
                    onAddAdminChatId = onAddBotAdminChatId,
                    onRemoveAdminChatId = onRemoveBotAdminChatId,
                    onSendAdminPanel = onSendBotAdminPanel
                )
                3 -> AdminFilesAndZipTab(
                    vaultModules = vaultModules,
                    requirements = requirements,
                    statusMessage = adminStatusMessage,
                    encryptionEnabled = policy.encryptionEnabled,
                    onUploadZipClick = { zipPicker.launch(arrayOf("*/*")) },
                    onUploadFileClick = { filePicker.launch(arrayOf("*/*")) },
                    onAddRequirement = onAddCustomRequirement,
                    onRemoveRequirement = onRemoveRequirement,
                    onRunModule = { name ->
                        onRunModule(name)
                        Toast.makeText(context, "Running $name", Toast.LENGTH_SHORT).show()
                    },
                    onEditModule = { name -> editingModuleName = name },
                    onDeleteModule = onDeleteModule,
                    onRestoreDefaults = onRestoreDefaultFiles
                )
                4 -> AdminFreePostTab(
                    policy = policy,
                    onUpdateVipBanner = onUpdateVipBanner,
                    onPostFreeDrop = onPostFreeDrop
                )
                5 -> AdminDevicesTab(
                    liveDevices = liveDevices,
                    blockedDevices = blockedDevices,
                    tamperAlerts = tamperAlerts,
                    onToggleBlockDevice = onToggleBlockDevice,
                    onMarkAlertsRead = onMarkAlertsRead,
                    onClearAlerts = onClearAlerts
                )
                6 -> AdminSecurityTab(
                    policy = policy,
                    vaultModules = vaultModules,
                    cloudAccountLabel = cloudAccountLabel,
                    isCloudSignedIn = isCloudSignedIn,
                    isRtdbConnected = isRtdbConnected,
                    onPolicyChanged = onPolicyChanged,
                    onReSealVault = onReSealVault,
                    onConnectGoogle = onConnectGoogle,
                    onSignOut = onSignOutGoogle
                )
                else -> AdminStudioTab(
                    policy = policy,
                    onSaveStudioPolicy = onPolicyChanged
                )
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
private fun AdminKeysTab(
    issuedKeys: List<LicenseKeySummary>,
    defaultPrefix: String,
    nowMs: Long,
    onGenerateKey: (maxDevices: Int, durationMinutes: Long, note: String, prefix: String, allowUserReset: Boolean) -> Unit,
    onResetKey: (String) -> Unit,
    onToggleRevoke: (String, Boolean) -> Unit,
    onToggleKeyResettable: (String, Boolean) -> Unit,
    onDeleteKey: (String) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var selectedDevicePreset by remember { mutableIntStateOf(1) }
    var customDevicesText by remember { mutableStateOf("1") }
    var selectedDurationPreset by remember { mutableIntStateOf(1440) }
    var customDurationText by remember { mutableStateOf("1") }
    var customUnit by remember { mutableStateOf(AdminDurationUnit.DAYS) }
    var prefixInput by remember(defaultPrefix) { mutableStateOf(defaultPrefix) }
    var allowUserReset by remember { mutableStateOf(true) }
    var noteText by remember { mutableStateOf("") }

    val resolvedDevices = if (selectedDevicePreset > 0) selectedDevicePreset else (customDevicesText.toIntOrNull() ?: 1).coerceAtLeast(1)
    val resolvedMinutes = if (selectedDurationPreset > 0) selectedDurationPreset.toLong() else {
        (customDurationText.toLongOrNull() ?: 1L).coerceAtLeast(1L) * customUnit.multiplierMinutes
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = OwnerCardBg,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.admin_max_devices_label), style = MaterialTheme.typography.labelMedium, color = NeonCyan)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "1 Dev", 2 to "2 Dev", 5 to "5 Dev", 10 to "10 Dev", -1 to "Custom").forEach { (v, lbl) ->
                    SelectorChip(lbl, selectedDevicePreset == v, { selectedDevicePreset = v })
                }
            }
            if (selectedDevicePreset == -1) {
                OutlinedTextField(
                    value = customDevicesText,
                    onValueChange = { t -> customDevicesText = t.filter { it.isDigit() } },
                    modifier = Modifier.fillMaxWidth().testTag("admin_custom_devices_input"),
                    label = { Text(stringResource(R.string.admin_custom_devices_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = NeonCyan, unfocusedBorderColor = BorderSubtle, focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary)
                )
            }

            Text(stringResource(R.string.admin_expiry_duration_label), style = MaterialTheme.typography.labelMedium, color = NeonCyan)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "1 Min", 60 to "1 Hr", 1440 to "1 Day", 10080 to "7 Days", 43200 to "30 Days", -1 to "Custom").forEach { (m, lbl) ->
                    SelectorChip(lbl, selectedDurationPreset == m, { selectedDurationPreset = m })
                }
            }
            if (selectedDurationPreset == -1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = customDurationText,
                        onValueChange = { t -> customDurationText = t.filter { it.isDigit() } },
                        modifier = Modifier.weight(1f).testTag("admin_custom_duration_input"),
                        label = { Text(stringResource(R.string.admin_custom_duration_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = NeonCyan, unfocusedBorderColor = BorderSubtle, focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary)
                    )
                    AdminDurationUnit.entries.forEach { u ->
                        SelectorChip(u.label, customUnit == u, { customUnit = u })
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectorChip("SR-GAMER", prefixInput == "SR-GAMER", { prefixInput = "SR-GAMER" })
                SelectorChip("SR Standard", prefixInput == "SR", { prefixInput = "SR" })
            }

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Allow User Self-Reset in Bot", style = MaterialTheme.typography.labelMedium, color = TextPrimary, modifier = Modifier.weight(1f))
                Switch(
                    checked = allowUserReset,
                    onCheckedChange = { allowUserReset = it },
                    colors = SwitchDefaults.colors(checkedThumbColor = OwnerCanvasBg, checkedTrackColor = NeonCyan)
                )
            }

            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.admin_note_label)) },
                placeholder = { Text(stringResource(R.string.admin_note_hint)) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = NeonCyan, unfocusedBorderColor = BorderSubtle, focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary)
            )

            Button(
                onClick = {
                    onGenerateKey(resolvedDevices, resolvedMinutes, noteText, prefixInput, allowUserReset)
                    noteText = ""
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("admin_generate_key_button"),
                colors = ButtonDefaults.buttonColors(containerColor = VipGold, contentColor = OwnerCanvasBg)
            ) {
                Text(
                    text = "${stringResource(R.string.admin_generate_button)} ($resolvedDevices dev • ${LicenseManager.formatDurationCompact(resolvedMinutes)})",
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    Text(
        text = "${stringResource(R.string.admin_issued_keys_title)} (${issuedKeys.size})",
        style = MaterialTheme.typography.labelMedium,
        color = TextSecondary
    )

    if (issuedKeys.isEmpty()) {
        Text(stringResource(R.string.admin_no_keys), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
    } else {
        issuedKeys.forEach { item ->
            AdminKeyListCard(
                item = item,
                nowMs = nowMs,
                onCopy = {
                    clipboard.setText(AnnotatedString(item.keyCode))
                    Toast.makeText(context, context.getString(R.string.admin_key_copied), Toast.LENGTH_SHORT).show()
                },
                onReset = {
                    onResetKey(item.keyCode)
                    Toast.makeText(context, context.getString(R.string.admin_key_reset_done), Toast.LENGTH_SHORT).show()
                },
                onToggleRevoke = { onToggleRevoke(item.keyCode, !item.isRevoked) },
                onToggleResettable = { onToggleKeyResettable(item.keyCode, !item.allowUserReset) },
                onDelete = { onDeleteKey(item.keyCode) }
            )
        }
    }
}

@Composable
private fun AdminKeyListCard(
    item: LicenseKeySummary,
    nowMs: Long,
    onCopy: () -> Unit,
    onReset: () -> Unit,
    onToggleRevoke: () -> Unit,
    onToggleResettable: () -> Unit,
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
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.keyCode,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onCopy, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.cd_copy), tint = NeonCyan, modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.cd_delete), tint = NeonRed, modifier = Modifier.size(16.dp))
                }
            }
            Text(
                text = "$statusText • ${item.boundDevices.size}/${item.maxDevices} dev • Resets: ${item.resetCount}",
                style = MaterialTheme.typography.labelSmall,
                color = statusColor
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectorChip(stringResource(R.string.admin_reset_button), false, onReset, modifier = Modifier.testTag("admin_reset_key_${item.keyCode}"))
                SelectorChip(if (item.isRevoked) "Restore" else "Revoke", item.isRevoked, onToggleRevoke)
                SelectorChip(if (item.allowUserReset) "Self-Reset ON" else "Self-Reset OFF", item.allowUserReset, onToggleResettable)
            }
            if (item.note.isNotBlank()) {
                Text(item.note, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
        }
    }
}

@Composable
private fun AdminFilesAndZipTab(
    vaultModules: List<VaultModuleInfo>,
    requirements: List<RequirementStatus>,
    statusMessage: String?,
    encryptionEnabled: Boolean,
    onUploadZipClick: () -> Unit,
    onUploadFileClick: () -> Unit,
    onAddRequirement: (String) -> Unit,
    onRemoveRequirement: (String) -> Unit,
    onRunModule: (String) -> Unit,
    onEditModule: (String) -> Unit,
    onDeleteModule: (String) -> Unit,
    onRestoreDefaults: () -> Unit
) {
    var reqInput by remember { mutableStateOf("") }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = onUploadZipClick,
            modifier = Modifier.weight(1f).height(48.dp).testTag("admin_upload_zip_button"),
            colors = ButtonDefaults.buttonColors(containerColor = NeonCyan, contentColor = OwnerCanvasBg)
        ) {
            Icon(Icons.Filled.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.admin_upload_zip), fontWeight = FontWeight.Bold)
        }
        OutlinedButton(
            onClick = onUploadFileClick,
            modifier = Modifier.weight(1f).height(48.dp).testTag("admin_upload_file_button"),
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
            Text(statusMessage, style = MaterialTheme.typography.labelSmall, color = NeonGreen, modifier = Modifier.padding(10.dp))
        }
    }

    // Custom Pip / Requirement Manager (Admin can add/attach requirements cleanly!)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = OwnerCardBg,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "CUSTOM REQUIREMENTS & AUTO-INSTALL (${requirements.size})",
                style = MaterialTheme.typography.labelMedium,
                color = VipGold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = reqInput,
                    onValueChange = { reqInput = it },
                    modifier = Modifier.weight(1f).testTag("admin_add_requirement_input"),
                    label = { Text("Add pip requirement (e.g. httpx, aiohttp)") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = VipGold, unfocusedBorderColor = BorderSubtle, focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary)
                )
                IconButton(
                    onClick = {
                        if (reqInput.isNotBlank()) {
                            onAddRequirement(reqInput)
                            reqInput = ""
                        }
                    },
                    modifier = Modifier.size(48.dp).testTag("admin_add_requirement_btn")
                ) {
                    Icon(Icons.Filled.AddCircleOutline, contentDescription = "Install requirement", tint = NeonGreen)
                }
            }
            requirements.forEach { req ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = NeonGreen, modifier = Modifier.size(14.dp))
                    Text(req.packageName, style = MaterialTheme.typography.labelSmall, color = TextPrimary, modifier = Modifier.weight(1f))
                    Text(req.nativeRuntimeModule, style = MaterialTheme.typography.labelSmall, color = NeonCyan, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { onRemoveRequirement(req.packageName) }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cd_delete), tint = TextSecondary, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }

    // Encrypted Vault Modules List
    vaultModules.forEach { mod ->
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = SurfaceConsole,
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Filled.Code, contentDescription = null, tint = if (mod.isModified) NeonAmber else NeonCyan, modifier = Modifier.size(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(mod.fileName, style = MaterialTheme.typography.labelMedium, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val encLabel = if (encryptionEnabled) "AES-256 ENCRYPTED" else "VAULT READY"
                    Text("${mod.sizeBytes} B • ${if (mod.isModified) "CUSTOM / $encLabel" else encLabel}", style = MaterialTheme.typography.labelSmall, color = if (mod.isModified) NeonAmber else TextSecondary)
                }
                IconButton(
                    onClick = { onRunModule(mod.fileName) },
                    modifier = Modifier.size(36.dp).testTag("admin_run_module_${mod.fileName}")
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.cd_run_module), tint = NeonGreen, modifier = Modifier.size(18.dp))
                }
                SelectorChip("Edit", false, { onEditModule(mod.fileName) }, modifier = Modifier.testTag("admin_edit_module_${mod.fileName}"))
                IconButton(
                    onClick = { onDeleteModule(mod.fileName) },
                    modifier = Modifier.size(36.dp).testTag("admin_delete_module_${mod.fileName}")
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.cd_delete_module), tint = NeonRed, modifier = Modifier.size(18.dp))
                }
            }
        }
    }

    OutlinedButton(
        onClick = onRestoreDefaults,
        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("admin_restore_defaults_button"),
        border = BorderStroke(1.dp, BorderSubtle),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary)
    ) {
        Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(stringResource(R.string.admin_restore_defaults))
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

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.95f).heightIn(max = 640.dp),
            shape = RoundedCornerShape(20.dp),
            color = SurfaceElevated,
            border = BorderStroke(1.5.dp, NeonCyan)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${stringResource(R.string.admin_edit_code_title)}: $fileName", style = MaterialTheme.typography.titleSmall, color = NeonCyan, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cd_close), tint = TextSecondary)
                    }
                }
                OutlinedTextField(
                    value = codeText,
                    onValueChange = { codeText = it },
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 240.dp, max = 430.dp).testTag("admin_code_editor_input"),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily, color = TextPrimary),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = NeonCyan, unfocusedBorderColor = BorderSubtle, focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary)
                )
                Button(
                    onClick = { onSave(codeText) },
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("admin_save_code_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = OwnerCanvasBg)
                ) {
                    Text(stringResource(R.string.admin_save_code), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
