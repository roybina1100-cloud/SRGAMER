package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Monitor
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.local.LicenseManager
import com.example.data.remote.AiUiState
import com.example.engine.ConsoleLogLine
import com.example.engine.LogSeverity
import com.example.ui.theme.BorderSubtle
import com.example.ui.theme.DotGreen
import com.example.ui.theme.DotRed
import com.example.ui.theme.DotYellow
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
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.SurfaceInput
import com.example.ui.theme.TextInfoBlue
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.viewmodel.HostRuntimeStatus
import com.example.viewmodel.MainUiState

@Composable
fun SrTermHostScreen(
    uiState: MainUiState,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onRestartClick: () -> Unit,
    onCommandInputChange: (String) -> Unit,
    onSendCommand: () -> Unit,
    onWizardOptionSelected: (String) -> Unit,
    onQuickMacroSelected: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAdminCenter: () -> Unit,
    onOpenLicenseDialog: () -> Unit,
    onOpenHud: () -> Unit,
    onToggleBypass: (Boolean) -> Unit,
    onAiCheckAndStart: () -> Unit = {},
    onDismissAiBanner: () -> Unit = {}
) {
    val density = LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val isImeOpen = imeBottomPx > 0

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(horizontal = 14.dp, vertical = if (isImeOpen) 6.dp else 10.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp),
                verticalArrangement = Arrangement.spacedBy(if (isImeOpen) 8.dp else 12.dp)
            ) {
                TopHeaderBar(
                    hostStatus = uiState.hostStatus,
                    isAdminSession = uiState.isAdminSession,
                    onOpenAdminCenter = onOpenAdminCenter,
                    onSettingsClick = onOpenSettings
                )

                LiveConsoleCard(
                    modifier = Modifier.weight(1f),
                    uiState = uiState,
                    imeBottomPx = imeBottomPx,
                    onWizardOptionSelected = onWizardOptionSelected,
                    onQuickMacroSelected = onQuickMacroSelected,
                    onOpenLicenseDialog = onOpenLicenseDialog,
                    onOpenHud = onOpenHud,
                    onToggleBypass = onToggleBypass,
                    onAiCheckAndStart = onAiCheckAndStart,
                    onDismissAiBanner = onDismissAiBanner
                )

                ActionButtonsRow(
                    compact = isImeOpen,
                    onStartClick = onStartClick,
                    onStopClick = onStopClick,
                    onRestartClick = onRestartClick
                )

                CommandInputBar(
                    value = uiState.commandInput,
                    inputLocked = uiState.adminPolicy.terminalInputLock && !uiState.isAdminSession,
                    onValueChange = onCommandInputChange,
                    onSend = onSendCommand
                )
            }
        }
    }
}

@Composable
private fun TopHeaderBar(
    hostStatus: HostRuntimeStatus,
    isAdminSession: Boolean,
    onOpenAdminCenter: () -> Unit,
    onSettingsClick: () -> Unit
) {
    val statusColor = when (hostStatus) {
        HostRuntimeStatus.READY -> NeonCyan
        HostRuntimeStatus.RUNNING -> NeonGreen
        HostRuntimeStatus.STOPPED -> NeonRed
    }
    val statusBg = when (hostStatus) {
        HostRuntimeStatus.READY -> PillCyanBg
        HostRuntimeStatus.RUNNING -> PillGreenBg
        HostRuntimeStatus.STOPPED -> PillRedBg
    }
    val statusText = when (hostStatus) {
        HostRuntimeStatus.READY -> stringResource(R.string.status_ready)
        HostRuntimeStatus.RUNNING -> stringResource(R.string.status_running)
        HostRuntimeStatus.STOPPED -> stringResource(R.string.status_stopped)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = SurfaceElevated,
        border = BorderStroke(1.5.dp, NeonCyan)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(PillCyanBg)
                    .border(1.5.dp, NeonCyan, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Terminal,
                    contentDescription = stringResource(R.string.cd_terminal_icon),
                    tint = NeonCyan,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Text(
                text = stringResource(R.string.header_title),
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.width(10.dp))

            Surface(
                shape = RoundedCornerShape(50),
                color = statusBg,
                border = BorderStroke(1.dp, statusColor)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (isAdminSession) {
                Surface(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onOpenAdminCenter)
                        .testTag("header_admin_shortcut_btn"),
                    shape = RoundedCornerShape(50),
                    color = PillAmberBg,
                    border = BorderStroke(1.dp, NeonAmber)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "OWNER",
                            style = MaterialTheme.typography.labelSmall,
                            color = NeonAmber,
                            maxLines = 1
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
            }

            IconButton(
                onClick = onSettingsClick,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("settings_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.cd_settings),
                    tint = NeonAmber,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
private fun LiveConsoleCard(
    modifier: Modifier = Modifier,
    uiState: MainUiState,
    imeBottomPx: Int,
    onWizardOptionSelected: (String) -> Unit,
    onQuickMacroSelected: (String) -> Unit,
    onOpenLicenseDialog: () -> Unit,
    onOpenHud: () -> Unit,
    onToggleBypass: (Boolean) -> Unit,
    onAiCheckAndStart: () -> Unit,
    onDismissAiBanner: () -> Unit
) {
    val listState = rememberLazyListState()
    var consoleViewportHeightPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(
        uiState.consoleLogs.size,
        uiState.wizardOptions,
        uiState.commandInput,
        imeBottomPx,
        consoleViewportHeightPx
    ) {
        if (uiState.consoleLogs.isNotEmpty()) {
            listState.scrollToItem(uiState.consoleLogs.lastIndex)
        }
    }

    val consoleStateLabel = when (uiState.hostStatus) {
        HostRuntimeStatus.READY -> stringResource(R.string.console_state_idle)
        HostRuntimeStatus.RUNNING -> stringResource(R.string.console_state_running)
        HostRuntimeStatus.STOPPED -> stringResource(R.string.console_state_stopped)
    }

    val unlocked = uiState.isLicenseActive
    val gradientBorder = Brush.verticalGradient(
        colors = listOf(NeonCyan, NeonCyan.copy(alpha = 0.7f), NeonPink)
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .border(1.5.dp, gradientBorder, RoundedCornerShape(22.dp)),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Card Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(DotRed))
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(DotYellow))
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(DotGreen))
                }

                Spacer(modifier = Modifier.width(14.dp))

                Text(
                    text = stringResource(R.string.console_title),
                    style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 2.sp),
                    color = TextSecondary,
                    maxLines = 1
                )

                Spacer(modifier = Modifier.weight(1f))

                Text(
                    text = consoleStateLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (uiState.hostStatus == HostRuntimeStatus.STOPPED) NeonRed else NeonCyan
                )

                Spacer(modifier = Modifier.width(6.dp))

                IconButton(
                    onClick = onOpenLicenseDialog,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("console_lock_button")
                ) {
                    Icon(
                        imageVector = if (unlocked) Icons.Filled.LockOpen else Icons.Filled.Lock,
                        contentDescription = stringResource(R.string.cd_lock_status),
                        tint = if (unlocked) NeonGreen else NeonRed,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            HorizontalDivider(color = BorderSubtle, thickness = 1.dp)

            // Scrollable Console Area
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { size -> consoleViewportHeightPx = size.height }
                    .testTag("live_console_list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(uiState.consoleLogs, key = { it.id }) { line ->
                    ConsoleLineItem(line = line)
                }
            }

            AnimatedVisibility(visible = uiState.isPreparingStart) {
                StartLoadingBanner(stageText = uiState.startLoadingStage)
            }

            AnimatedVisibility(visible = uiState.aiUiState !is AiUiState.Idle) {
                AiPreflightBanner(
                    aiState = uiState.aiUiState,
                    onRetry = onAiCheckAndStart,
                    onDismiss = onDismissAiBanner
                )
            }

            if (uiState.wizardOptions.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SurfaceElevated.copy(alpha = 0.45f))
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    uiState.wizardOptions.forEach { option ->
                        Surface(
                            modifier = Modifier
                                .height(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onWizardOptionSelected(option.inputValue) }
                                .testTag("wizard_option_${option.inputValue}"),
                            shape = RoundedCornerShape(10.dp),
                            color = PillCyanBg,
                            border = BorderStroke(1.dp, NeonCyan)
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = NeonCyan,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            } else {
                val bypassOn = uiState.sandboxConfig.bypassEnabled
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SurfaceElevated.copy(alpha = 0.45f))
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onToggleBypass(!bypassOn) }
                            .testTag("bypass_status_pill"),
                        shape = RoundedCornerShape(10.dp),
                        color = if (bypassOn) PillGreenBg else PillAmberBg,
                        border = BorderStroke(1.dp, if (bypassOn) NeonGreen else NeonAmber)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(if (bypassOn) R.string.bypass_on else R.string.bypass_off),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (bypassOn) NeonGreen else NeonAmber,
                                maxLines = 1
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onAiCheckAndStart)
                            .testTag("ai_check_start_button"),
                        shape = RoundedCornerShape(10.dp),
                        color = PillCyanBg,
                        border = BorderStroke(1.dp, NeonCyan)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = NeonCyan,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(R.string.ai_check_start_pill),
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonCyan,
                                maxLines = 1
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onQuickMacroSelected("pip install -r requirements.txt") }
                            .testTag("quick_macro_install_deps"),
                        shape = RoundedCornerShape(10.dp),
                        color = PillCyanBg,
                        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.7f))
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "install deps",
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonCyan,
                                maxLines = 1
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onQuickMacroSelected("fix") }
                            .testTag("quick_macro_fix"),
                        shape = RoundedCornerShape(10.dp),
                        color = PillGreenBg,
                        border = BorderStroke(1.dp, NeonGreen.copy(alpha = 0.75f))
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.quick_macro_fix),
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonGreen,
                                maxLines = 1
                            )
                        }
                    }

                    if (uiState.adminPolicy.userPanelAiAssistant) {
                        listOf(
                            "run main.py" to "run main.py",
                            "run guest_generator.py" to "guest_generator",
                            "bypass homor_rudp.py" to "run bypass"
                        ).forEach { (cmd, label) ->
                            Surface(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .height(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onQuickMacroSelected(cmd) }
                                    .testTag("quick_macro_$label"),
                                shape = RoundedCornerShape(10.dp),
                                color = PillAmberBg,
                                border = BorderStroke(1.dp, NeonAmber.copy(alpha = 0.7f))
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = NeonAmber,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = BorderSubtle, thickness = 1.dp)

            // Card Footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SurfaceElevated.copy(alpha = 0.6f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.sandbox_prefix, uiState.sandboxLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(0.95f)
                )

                val keyLabel = if (unlocked) {
                    val rem = uiState.activeLicense?.remainingMs(uiState.nowMs) ?: 0L
                    if (rem > 0L) "KEY ${LicenseManager.formatCountdown(rem)}" else stringResource(R.string.key_active)
                } else {
                    stringResource(R.string.key_locked)
                }

                Surface(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onOpenLicenseDialog)
                        .testTag("license_status_pill"),
                    shape = RoundedCornerShape(50),
                    color = if (unlocked) PillGreenBg else PillAmberBg,
                    border = BorderStroke(1.dp, if (unlocked) NeonGreen else NeonAmber)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = keyLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (unlocked) NeonGreen else NeonAmber,
                            maxLines = 1
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onOpenHud)
                        .testTag("hud_button"),
                    shape = RoundedCornerShape(50),
                    color = PillCyanBg,
                    border = BorderStroke(1.dp, NeonCyan)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Monitor,
                            contentDescription = null,
                            tint = NeonCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = stringResource(R.string.hud_button),
                            style = MaterialTheme.typography.labelSmall,
                            color = NeonCyan,
                            maxLines = 1
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.footer_brand),
                    style = MaterialTheme.typography.labelSmall,
                    color = NeonCyan,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun StartLoadingBanner(stageText: String) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("start_loading_banner"),
        shape = RoundedCornerShape(14.dp),
        color = PillCyanBg,
        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.85f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = NeonCyan
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stageText.ifBlank { stringResource(R.string.start_decrypt_subtitle) },
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = NeonCyan,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.start_decrypt_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun AiPreflightBanner(
    aiState: AiUiState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    if (aiState is AiUiState.Idle) return

    val accent = when (aiState) {
        is AiUiState.Success -> NeonGreen
        is AiUiState.Error -> NeonRed
        else -> NeonCyan
    }
    val bg = when (aiState) {
        is AiUiState.Success -> PillGreenBg
        is AiUiState.Error -> PillRedBg
        else -> PillCyanBg
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("ai_preflight_banner"),
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.85f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (aiState) {
                is AiUiState.Loading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = NeonCyan
                    )
                    Text(
                        text = stringResource(R.string.ai_checking_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                is AiUiState.Streaming -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = NeonCyan
                    )
                    Text(
                        text = aiState.statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                is AiUiState.Success -> {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = NeonGreen,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.ai_ready_prefix, aiState.report.modelUsed),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = NeonGreen,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = aiState.report.howItWorks,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Prefix: ${aiState.report.resolvedNickPrefix} • ${aiState.report.resolvedBioSummary} • Bypass ${if (aiState.report.recommendBypassOn) "ON" else "OFF"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                is AiUiState.Error -> {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.ai_error_title),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = NeonRed,
                            maxLines = 1
                        )
                        Text(
                            text = aiState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onRetry)
                            .testTag("ai_retry_button"),
                        shape = RoundedCornerShape(10.dp),
                        color = PillAmberBg,
                        border = BorderStroke(1.dp, NeonAmber)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.ai_retry_button),
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonAmber,
                                maxLines = 1
                            )
                        }
                    }
                }
                AiUiState.Idle -> Unit
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("ai_banner_dismiss_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.cd_ai_dismiss),
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun ConsoleLineItem(line: ConsoleLogLine) {
    val color = when (line.severity) {
        LogSeverity.INFO -> if (line.text.startsWith("$ ready")) TextSecondary else TextInfoBlue
        LogSeverity.SUCCESS -> NeonGreen
        LogSeverity.WARNING -> NeonAmber
        LogSeverity.ERROR -> NeonRed
        LogSeverity.ACCENT -> NeonCyan
        LogSeverity.COMMAND -> TextPrimary
    }
    Text(
        text = line.text,
        style = MaterialTheme.typography.bodyMedium.copy(
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 12.5.sp
        ),
        color = color
    )
}

@Composable
private fun ActionButtonsRow(
    compact: Boolean,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onRestartClick: () -> Unit
) {
    val pillHeight = if (compact) 44.dp else 52.dp
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        NeonActionPill(
            modifier = Modifier
                .weight(1f)
                .height(pillHeight)
                .testTag("start_button"),
            label = stringResource(R.string.action_start),
            icon = Icons.Filled.PlayArrow,
            accentColor = NeonGreen,
            containerColor = PillGreenBg,
            onClick = onStartClick
        )
        NeonActionPill(
            modifier = Modifier
                .weight(1f)
                .height(pillHeight)
                .testTag("stop_button"),
            label = stringResource(R.string.action_stop),
            icon = Icons.Filled.Stop,
            accentColor = NeonRed,
            containerColor = PillRedBg,
            onClick = onStopClick
        )
        NeonActionPill(
            modifier = Modifier
                .weight(1f)
                .height(pillHeight)
                .testTag("restart_button"),
            label = stringResource(R.string.action_restart),
            icon = Icons.Filled.Refresh,
            accentColor = NeonCyan,
            containerColor = PillCyanBg,
            onClick = onRestartClick
        )
    }
}

@Composable
private fun NeonActionPill(
    modifier: Modifier = Modifier,
    label: String,
    icon: ImageVector,
    accentColor: Color,
    containerColor: Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(26.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(26.dp),
        color = containerColor,
        border = BorderStroke(1.2.dp, accentColor)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accentColor,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = accentColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CommandInputBar(
    value: String,
    inputLocked: Boolean,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp),
        shape = RoundedCornerShape(28.dp),
        color = SurfaceInput,
        border = BorderStroke(1.dp, if (inputLocked) NeonRed.copy(alpha = 0.6f) else BorderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 18.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold
                ),
                color = if (inputLocked) NeonRed else NeonCyan
            )

            Spacer(modifier = Modifier.width(10.dp))

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (inputLocked) {
                    Text(
                        text = stringResource(R.string.command_locked_hint),
                        style = MaterialTheme.typography.bodyLarge,
                        color = NeonRed.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    if (value.isEmpty()) {
                        Text(
                            text = stringResource(R.string.command_hint),
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("command_input_field"),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextPrimary),
                        cursorBrush = SolidColor(NeonCyan),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onSend() })
                    )
                }
            }

            IconButton(
                onClick = onSend,
                enabled = !inputLocked,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("send_command_button")
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (inputLocked) BorderSubtle else NeonCyan),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.cd_send_command),
                        tint = MaterialTheme.colorScheme.background,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}
