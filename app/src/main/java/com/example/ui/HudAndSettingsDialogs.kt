package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Monitor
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.local.SandboxConfig
import com.example.ui.theme.BorderSubtle
import com.example.ui.theme.NeonAmber
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonPink
import com.example.ui.theme.PillCyanBg
import com.example.ui.theme.PillGreenBg
import com.example.ui.theme.SurfaceConsole
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.viewmodel.MainUiState

@Composable
fun SettingsConfigDialog(
    currentConfig: SandboxConfig,
    installedFileCount: Int,
    onSave: (SandboxConfig) -> Unit,
    onOpenAdminGate: () -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    var region by remember { mutableStateOf(currentConfig.region) }
    var botCount by remember { mutableIntStateOf(currentConfig.botCount) }
    var guildId by remember { mutableStateOf(currentConfig.guildId) }
    var autoFallback by remember { mutableStateOf(currentConfig.autoFallback) }
    var proxyMode by remember { mutableStateOf(currentConfig.proxyMode) }
    var customProxy by remember { mutableStateOf(currentConfig.customProxy) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 660.dp),
            shape = RoundedCornerShape(22.dp),
            color = SurfaceElevated,
            border = BorderStroke(1.5.dp, NeonAmber)
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Settings, contentDescription = null, tint = NeonAmber)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.settings_title),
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
                    text = stringResource(R.string.settings_region_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = NeonCyan
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf("IND", "BD").forEach { r ->
                        SelectorChip(
                            label = r,
                            selected = region == r,
                            onClick = { region = r }
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.settings_squad_size_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = NeonCyan
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(4, 8, 12, 25).forEach { count ->
                        SelectorChip(
                            label = "$count Bots",
                            selected = botCount == count,
                            onClick = { botCount = count }
                        )
                    }
                }

                OutlinedTextField(
                    value = guildId,
                    onValueChange = { guildId = it.filter { ch -> ch.isDigit() } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.settings_guild_id_label)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NeonCyan,
                        unfocusedBorderColor = BorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    )
                )

                Text(
                    text = stringResource(R.string.settings_proxy_mode_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = NeonCyan
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("AUTO", "CUSTOM", "DIRECT").forEach { mode ->
                        SelectorChip(
                            label = mode,
                            selected = proxyMode == mode,
                            onClick = { proxyMode = mode }
                        )
                    }
                }

                if (proxyMode == "CUSTOM") {
                    OutlinedTextField(
                        value = customProxy,
                        onValueChange = { customProxy = it.trim() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_custom_proxy_input"),
                        label = { Text(stringResource(R.string.settings_custom_proxy_label)) },
                        placeholder = { Text(stringResource(R.string.settings_custom_proxy_hint)) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = NeonCyan,
                            unfocusedBorderColor = BorderSubtle,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_auto_recover_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = TextPrimary
                        )
                        Text(
                            text = stringResource(R.string.settings_auto_recover_desc),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = autoFallback,
                        onCheckedChange = { autoFallback = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = NeonGreen,
                            checkedTrackColor = PillGreenBg
                        )
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = SurfaceConsole,
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.settings_workspace_files_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                        Text(
                            text = "$installedFileCount / 18 Ready",
                            style = MaterialTheme.typography.labelSmall,
                            color = NeonGreen
                        )
                    }
                }

                Button(
                    onClick = {
                        onSave(
                            currentConfig.copy(
                                region = region,
                                botCount = botCount,
                                guildId = guildId.ifBlank { "3057112074" },
                                autoFallback = autoFallback,
                                proxyMode = proxyMode,
                                customProxy = customProxy
                            )
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_save_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonCyan,
                        contentColor = MaterialTheme.colorScheme.background
                    )
                ) {
                    Text(stringResource(R.string.settings_save_button), fontWeight = FontWeight.Bold)
                }

                HorizontalDivider(color = BorderSubtle)

                OutlinedButton(
                    onClick = onOpenAdminGate,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("admin_access_button"),
                    border = BorderStroke(1.dp, NeonPink),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonPink)
                ) {
                    Icon(Icons.Filled.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.settings_admin_access_button))
                }
            }
        }
    }
}

@Composable
fun LiveHudDialog(
    uiState: MainUiState,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    var activeTab by remember { mutableIntStateOf(0) }
    val tabs = listOf(
        stringResource(R.string.hud_tab_squad),
        stringResource(R.string.hud_tab_accounts),
        stringResource(R.string.hud_tab_clans),
        stringResource(R.string.hud_tab_deps)
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 650.dp),
            shape = RoundedCornerShape(22.dp),
            color = SurfaceElevated,
            border = BorderStroke(1.5.dp, NeonCyan)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Monitor, contentDescription = null, tint = NeonCyan)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.hud_title),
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

                // Summary Strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HudMetricChip(
                        modifier = Modifier.weight(1f),
                        label = "GLORY",
                        value = uiState.glorySnapshot.totalGlory.toString(),
                        accent = NeonGreen
                    )
                    HudMetricChip(
                        modifier = Modifier.weight(1f),
                        label = "ACCOUNTS",
                        value = uiState.loadedAccounts.size.toString(),
                        accent = NeonCyan
                    )
                    HudMetricChip(
                        modifier = Modifier.weight(1f),
                        label = "SQUADS",
                        value = uiState.activeSquads.size.toString(),
                        accent = NeonPink
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    tabs.forEachIndexed { idx, title ->
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { activeTab = idx },
                            shape = RoundedCornerShape(10.dp),
                            color = if (activeTab == idx) PillCyanBg else SurfaceConsole,
                            border = BorderStroke(1.dp, if (activeTab == idx) NeonCyan else BorderSubtle)
                        ) {
                            Column(
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (activeTab == idx) NeonCyan else TextSecondary
                                )
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (activeTab) {
                        0 -> {
                            item {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    color = SurfaceConsole,
                                    border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.5f))
                                ) {
                                    Text(
                                        text = "Proxy Route: ${uiState.activeProxyLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = NeonCyan,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                    )
                                }
                            }
                            if (uiState.activeSquads.isEmpty()) {
                                item {
                                    Text(
                                        text = "No active squads running. Tap START to initialize BR squads.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = TextSecondary
                                    )
                                }
                            } else {
                                items(uiState.activeSquads, key = { it.squadNumber }) { squad ->
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        color = SurfaceConsole,
                                        border = BorderStroke(1.dp, BorderSubtle)
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp)) {
                                            Text(
                                                text = "Squad #${squad.squadNumber} • ${squad.leaderName} (${squad.members.size} bots)",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = NeonCyan
                                            )
                                            Text(
                                                text = "${squad.status} • Matches: ${squad.matchesCompleted}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = NeonGreen
                                            )
                                            Text(
                                                text = "Gateway: ${squad.gatewayEndpoint}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = TextSecondary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        1 -> {
                            items(uiState.loadedAccounts, key = { it.uid }) { acc ->
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = SurfaceConsole,
                                    border = BorderStroke(1.dp, BorderSubtle)
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            text = "${acc.name} • UID ${acc.uid}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = TextPrimary
                                        )
                                        Text(
                                            text = "${acc.region} • LV.${acc.level} • Clan ${acc.clanId}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = NeonCyan
                                        )
                                    }
                                }
                            }
                        }
                        2 -> {
                            items(uiState.clanHistory, key = { it.clanId }) { clan ->
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = SurfaceConsole,
                                    border = BorderStroke(1.dp, BorderSubtle)
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            text = "Clan ${clan.clanId}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = NeonAmber
                                        )
                                        Text(
                                            text = "Total Glory: ${clan.latestTotalGlory} (+${clan.totalGained}) • Weekly: ${clan.weeklyGlory}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = NeonGreen
                                        )
                                        Text(
                                            text = "Last Sync: ${clan.lastUpdatedTime} (${clan.entryCount} snapshots)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                        else -> {
                            val reqs = uiState.workspaceReport?.requirements.orEmpty()
                            items(reqs, key = { it.packageName }) { req ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = NeonGreen,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = req.packageName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = TextPrimary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = req.nativeRuntimeModule,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = NeonCyan
                                    )
                                }
                            }
                            val files = uiState.workspaceReport?.installedFiles.orEmpty()
                            items(files, key = { it }) { fileName ->
                                Text(
                                    text = "🔒 $fileName [AES-256 Vault]",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HudMetricChip(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = SurfaceConsole,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            Text(text = value, style = MaterialTheme.typography.titleMedium, color = accent)
        }
    }
}
