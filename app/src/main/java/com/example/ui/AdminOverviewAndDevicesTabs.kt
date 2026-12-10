package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.LicenseKeySummary
import com.example.data.remote.AdminControlPolicy
import com.example.data.remote.BlockedDeviceRecord
import com.example.data.remote.DevicePresenceInfo
import com.example.data.remote.TamperAlertRecord
import com.example.ui.theme.BorderSubtle
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonAmber
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonRed
import com.example.ui.theme.OwnerCanvasBg
import com.example.ui.theme.OwnerCardBg
import com.example.ui.theme.PillCyanBg
import com.example.ui.theme.PillGreenBg
import com.example.ui.theme.PillRedBg
import com.example.ui.theme.SurfaceConsole
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VipGold

@Composable
fun AdminOverviewTab(
    issuedKeys: List<LicenseKeySummary>,
    liveDevices: List<DevicePresenceInfo>,
    blockedDevices: List<BlockedDeviceRecord>,
    tamperAlerts: List<TamperAlertRecord>,
    policy: AdminControlPolicy,
    nowMs: Long,
    onPolicyChanged: (AdminControlPolicy) -> Unit
) {
    val activeKeysCount = issuedKeys.count { !it.isRevoked && !it.isExpired(nowMs) }
    val totalKeysCount = issuedKeys.size
    val vipLiveCount = liveDevices.count { it.isVip }
    val unreadAlerts = tamperAlerts.count { !it.read }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 2x2 KPI Cards matching Screenshot 3
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OverviewKpiCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Filled.Key,
                accent = NeonCyan,
                valueText = "$activeKeysCount / $totalKeysCount",
                label = "OPEN VIP KEYS"
            )
            OverviewKpiCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Filled.Devices,
                accent = VipGold,
                valueText = "${liveDevices.size} ($vipLiveCount VIP)",
                label = "LIVE USERS"
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OverviewKpiCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Filled.Block,
                accent = NeonRed,
                valueText = "${blockedDevices.size}",
                label = "BLOCKED DEVICES"
            )
            OverviewKpiCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Filled.Warning,
                accent = if (unreadAlerts > 0) NeonAmber else NeonGreen,
                valueText = "$unreadAlerts unread",
                label = "TAMPER ALERTS"
            )
        }

        // LIVE CONTROL SWITCHES Card matching Screenshot 3
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = OwnerCardBg,
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "LIVE CONTROL SWITCHES",
                    style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 1.4.sp),
                    color = NeonCyan
                )

                LiveControlSwitchRow(
                    title = "VIP-Only Mode",
                    desc = "Require an active VIP key before non-admin users can start runtime.",
                    checked = policy.vipOnlyMode,
                    testTag = "switch_vip_only_mode",
                    onCheckedChange = { onPolicyChanged(policy.copy(vipOnlyMode = it)) }
                )

                LiveControlSwitchRow(
                    title = "Terminal Input Lock",
                    desc = "Disable command input for non-admin users",
                    checked = policy.terminalInputLock,
                    testTag = "switch_terminal_input_lock",
                    onCheckedChange = { onPolicyChanged(policy.copy(terminalInputLock = it)) }
                )

                LiveControlSwitchRow(
                    title = "Pause Runtime Launches",
                    desc = "Temporarily hold all non-admin START requests across devices.",
                    checked = policy.pauseRuntimeLaunches,
                    testTag = "switch_pause_runtime_launches",
                    onCheckedChange = { onPolicyChanged(policy.copy(pauseRuntimeLaunches = it)) }
                )

                LiveControlSwitchRow(
                    title = "Server Under Maintenance",
                    desc = "Display full-screen maintenance lock to non-admin clients.",
                    checked = policy.maintenanceEnabled,
                    testTag = "switch_server_maintenance",
                    onCheckedChange = { onPolicyChanged(policy.copy(maintenanceEnabled = it)) }
                )

                LiveControlSwitchRow(
                    title = "Force Update Gate",
                    desc = "Enforce minimum versionCode (${policy.minVersionCode}) on launch.",
                    checked = policy.forceUpdateGate,
                    testTag = "switch_force_update_gate",
                    onCheckedChange = { onPolicyChanged(policy.copy(forceUpdateGate = it)) }
                )

                LiveControlSwitchRow(
                    title = "User Panel Quick Commands",
                    desc = "Allow connected users to tap macro launch shortcuts inside Console.",
                    checked = policy.userPanelAiAssistant,
                    testTag = "switch_user_panel_assistant",
                    onCheckedChange = { onPolicyChanged(policy.copy(userPanelAiAssistant = it)) }
                )

                LiveControlSwitchRow(
                    title = "Auto-Install Requirements",
                    desc = "Automatically detect & verify missing script packages on file upload.",
                    checked = policy.autoInstallRequirements,
                    testTag = "switch_auto_install_reqs",
                    onCheckedChange = { onPolicyChanged(policy.copy(autoInstallRequirements = it)) }
                )

                LiveControlSwitchRow(
                    title = "Stealth Vault & Firebase Encryption",
                    desc = "Keep vault modules & Firebase payloads AES-256 encrypted while executing seamlessly.",
                    checked = policy.encryptionEnabled,
                    testTag = "switch_vault_encryption",
                    onCheckedChange = { onPolicyChanged(policy.copy(encryptionEnabled = it)) }
                )
            }
        }
    }
}

@Composable
private fun OverviewKpiCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    accent: Color,
    valueText: String,
    label: String
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = OwnerCardBg,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold
                ),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp),
                color = TextSecondary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun LiveControlSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary
            )
            Text(
                text = desc,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
            colors = SwitchDefaults.colors(
                checkedThumbColor = OwnerCanvasBg,
                checkedTrackColor = NeonCyan,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = SurfaceConsole,
                uncheckedBorderColor = BorderSubtle
            )
        )
    }
}

@Composable
fun AdminDevicesTab(
    liveDevices: List<DevicePresenceInfo>,
    blockedDevices: List<BlockedDeviceRecord>,
    tamperAlerts: List<TamperAlertRecord>,
    onToggleBlockDevice: (shieldId: String, blocked: Boolean, reason: String) -> Unit,
    onMarkAlertsRead: () -> Unit,
    onClearAlerts: () -> Unit
) {
    var manualShieldInput by remember { mutableStateOf("") }
    val blockedSet = remember(blockedDevices) { blockedDevices.map { it.shieldId.uppercase() }.toSet() }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Manual Shield Blocker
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
                Text(
                    text = "DEVICE SHIELD CONTROL (${liveDevices.size} LIVE)",
                    style = MaterialTheme.typography.labelLarge,
                    color = NeonCyan
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = manualShieldInput,
                        onValueChange = { manualShieldInput = it.uppercase() },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("admin_block_shield_input"),
                        label = { Text("SHIELD-XXXXX") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = NeonRed,
                            unfocusedBorderColor = BorderSubtle,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    Button(
                        onClick = {
                            if (manualShieldInput.isNotBlank()) {
                                onToggleBlockDevice(manualShieldInput.trim(), true, "Manually blocked by Admin")
                                manualShieldInput = ""
                            }
                        },
                        modifier = Modifier
                            .height(50.dp)
                            .testTag("admin_block_shield_btn"),
                        colors = ButtonDefaults.buttonColors(containerColor = NeonRed, contentColor = TextPrimary)
                    ) {
                        Text("Block")
                    }
                }
            }
        }

        // Connected Devices list
        if (liveDevices.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = SurfaceConsole,
                border = BorderStroke(1.dp, BorderSubtle)
            ) {
                Text(
                    text = "No live connected devices reported yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                    modifier = Modifier.padding(14.dp)
                )
            }
        } else {
            liveDevices.forEach { dev ->
                val isBlocked = dev.shieldId.uppercase() in blockedSet
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = SurfaceConsole,
                    border = BorderStroke(1.dp, if (isBlocked) NeonRed.copy(alpha = 0.65f) else BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${dev.shieldId} • ${dev.deviceModel.ifBlank { "Android" }}",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isBlocked) NeonRed else TextPrimary
                            )
                            Text(
                                text = if (dev.activeKeyCode.isNotBlank()) {
                                    "Key: ${dev.activeKeyCode} • ${if (dev.isVip) "VIP" else "Standard"}"
                                } else {
                                    "Unbound Guest Device"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (dev.isVip) VipGold else TextSecondary
                            )
                        }
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onToggleBlockDevice(dev.shieldId, !isBlocked, "Admin device toggle")
                                },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isBlocked) PillGreenBg else PillRedBg,
                            border = BorderStroke(1.dp, if (isBlocked) NeonGreen else NeonRed)
                        ) {
                            Text(
                                text = if (isBlocked) "Unblock" else "Block",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isBlocked) NeonGreen else NeonRed,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }

        if (blockedDevices.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = OwnerCardBg,
                border = BorderStroke(1.dp, NeonRed.copy(alpha = 0.45f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("BLOCKED DEVICES (${blockedDevices.size})", style = MaterialTheme.typography.labelMedium, color = NeonRed)
                    blockedDevices.forEach { rec ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(rec.shieldId, style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                                Text(rec.reason, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                            }
                            OutlinedButton(
                                onClick = { onToggleBlockDevice(rec.shieldId, false, "") },
                                border = BorderStroke(1.dp, NeonGreen),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonGreen)
                            ) {
                                Icon(Icons.Filled.LockOpen, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Unblock")
                            }
                        }
                    }
                }
            }
        }

        // Tamper Alerts section
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = OwnerCardBg,
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "TAMPER ALERTS (${tamperAlerts.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = NeonAmber
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Mark Read",
                            style = MaterialTheme.typography.labelSmall,
                            color = NeonCyan,
                            modifier = Modifier.clickable(onClick = onMarkAlertsRead)
                        )
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelSmall,
                            color = NeonRed,
                            modifier = Modifier.clickable(onClick = onClearAlerts)
                        )
                    }
                }
                HorizontalDivider(color = BorderSubtle)
                if (tamperAlerts.isEmpty()) {
                    Text(
                        text = "No tamper or invalid-key alerts logged.",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                } else {
                    tamperAlerts.take(15).forEach { alert ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (alert.read) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                                contentDescription = null,
                                tint = if (alert.read) TextSecondary else NeonAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(alert.shieldId, style = MaterialTheme.typography.labelSmall, color = NeonCyan)
                                Text(alert.reason, style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}
