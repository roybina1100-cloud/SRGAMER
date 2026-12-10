package com.example.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.R
import com.example.data.local.SandboxConfig
import com.example.data.remote.AdminControlPolicy
import com.example.ui.theme.BorderSubtle
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonAmber
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonPink
import com.example.ui.theme.NeonPurple
import com.example.ui.theme.NeonRed
import com.example.ui.theme.OwnerCanvasBg
import com.example.ui.theme.OwnerCardBg
import com.example.ui.theme.OwnerSectionBg
import com.example.ui.theme.PillAmberBg
import com.example.ui.theme.PillCyanBg
import com.example.ui.theme.PillGreenBg
import com.example.ui.theme.PillPurpleBg
import com.example.ui.theme.PillRedBg
import com.example.ui.theme.SurfaceConsole
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VipGold
import com.example.ui.theme.VipGoldBg

@Composable
fun SrSplashScreen() {
    val pulseTransition = rememberInfiniteTransition(label = "splash_pulse")
    val dotAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot_alpha"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OwnerCanvasBg)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_sr_emblem),
                contentDescription = stringResource(R.string.cd_emblem),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(116.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, NeonCyan.copy(alpha = 0.65f), CircleShape)
            )

            Text(
                text = stringResource(R.string.splash_brand_title),
                style = MaterialTheme.typography.titleLarge.copy(
                    letterSpacing = 3.2.sp,
                    fontSize = 19.sp
                ),
                color = VipGold
            )

            Spacer(modifier = Modifier.height(6.dp))

            Box(
                modifier = Modifier
                    .size(7.dp)
                    .alpha(dotAlpha)
                    .clip(CircleShape)
                    .background(NeonCyan)
            )

            Text(
                text = stringResource(R.string.splash_status_live),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = JetBrainsMonoFontFamily
                ),
                color = TextSecondary
            )
        }
    }
}

@Composable
fun VipLicenseGateScreen(
    deviceShieldId: String,
    policy: AdminControlPolicy,
    errorMessage: String?,
    isSyncing: Boolean,
    isDeviceBlocked: Boolean,
    onActivateKey: (String) -> Unit,
    onContinueFreeConsole: () -> Unit,
    onSyncStatus: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var keyInput by remember { mutableStateOf("") }
    var showKeyPlain by remember { mutableStateOf(false) }

    val versionBlocked = policy.forceUpdateGate && BuildConfig.VERSION_CODE < policy.minVersionCode
    val cardBorderBrush = Brush.linearGradient(
        colors = listOf(NeonCyan, VipGold, NeonPink)
    )
    val atmosphericGlow = Brush.radialGradient(
        colors = listOf(VipGold.copy(alpha = 0.14f), NeonCyan.copy(alpha = 0.05f), Color.Transparent),
        center = Offset(480f, 120f),
        radius = 650f
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OwnerCanvasBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 520.dp)
                .border(1.8.dp, cardBorderBrush, RoundedCornerShape(26.dp)),
            shape = RoundedCornerShape(26.dp),
            color = OwnerCardBg
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(atmosphericGlow)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Winged Emblem Header matching screenshot
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(104.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        NeonWingsBackdrop(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(82.dp)
                        )
                        Image(
                            painter = painterResource(id = R.drawable.img_sr_emblem),
                            contentDescription = stringResource(R.string.cd_emblem),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(92.dp)
                                .clip(CircleShape)
                                .border(2.dp, Brush.linearGradient(listOf(NeonCyan, NeonPink)), CircleShape)
                        )
                    }

                    // EXCLUSIVE VIP badge
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = VipGoldBg,
                        border = BorderStroke(1.dp, VipGold.copy(alpha = 0.7f))
                    ) {
                        Text(
                            text = stringResource(R.string.vip_badge_exclusive),
                            style = MaterialTheme.typography.labelSmall.copy(
                                letterSpacing = 2.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = VipGold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }

                    Text(
                        text = policy.vipTitle.ifBlank { "Fully VIP Access" },
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
                        color = VipGold,
                        textAlign = TextAlign.Center
                    )

                    Text(
                        text = policy.vipSubtitle.ifBlank { "Server-Verified Multi-Day VIP License" },
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary,
                        textAlign = TextAlign.Center
                    )

                    // Device Shield ID row (tappable to copy)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                clipboard.setText(AnnotatedString(deviceShieldId))
                                Toast.makeText(context, "$deviceShieldId copied", Toast.LENGTH_SHORT).show()
                            }
                            .testTag("vip_device_shield_chip"),
                        shape = RoundedCornerShape(14.dp),
                        color = SurfaceConsole,
                        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.25f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = null,
                                tint = NeonCyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.vip_device_shield_label),
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = deviceShieldId,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = JetBrainsMonoFontFamily
                                ),
                                color = NeonCyan
                            )
                        }
                    }

                    if (isDeviceBlocked) {
                        StatusLockBanner(
                            icon = Icons.Filled.Warning,
                            accent = NeonRed,
                            bg = PillRedBg,
                            title = "DEVICE BLOCKED BY ADMIN",
                            body = "Shield ID $deviceShieldId is restricted. Enter Admin key or contact owner."
                        )
                    } else if (policy.maintenanceEnabled) {
                        StatusLockBanner(
                            icon = Icons.Filled.Build,
                            accent = NeonAmber,
                            bg = PillAmberBg,
                            title = stringResource(R.string.maintenance_dialog_title),
                            body = policy.maintenanceMessage.ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE }
                        )
                    } else if (versionBlocked) {
                        StatusLockBanner(
                            icon = Icons.Filled.Warning,
                            accent = NeonRed,
                            bg = PillRedBg,
                            title = "UPDATE REQUIRED",
                            body = "Minimum versionCode ${policy.minVersionCode} required (current: ${BuildConfig.VERSION_CODE})."
                        )
                    }

                    // VIP Key + Admin Direct Auth Input Box
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = SurfaceConsole,
                        border = BorderStroke(1.dp, BorderSubtle)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedTextField(
                                value = keyInput,
                                onValueChange = { keyInput = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("vip_key_input"),
                                label = { Text(stringResource(R.string.vip_key_input_label)) },
                                singleLine = true,
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Key,
                                        contentDescription = null,
                                        tint = VipGold
                                    )
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = { showKeyPlain = !showKeyPlain },
                                        modifier = Modifier.testTag("vip_key_visibility_toggle")
                                    ) {
                                        Icon(
                                            imageVector = if (showKeyPlain) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                                            contentDescription = stringResource(R.string.cd_toggle_visibility),
                                            tint = TextSecondary
                                        )
                                    }
                                },
                                visualTransformation = if (showKeyPlain) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { onActivateKey(keyInput) }),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = VipGold,
                                    unfocusedBorderColor = BorderSubtle,
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary,
                                    focusedLabelColor = VipGold,
                                    unfocusedLabelColor = TextSecondary,
                                    cursorColor = VipGold
                                ),
                                shape = RoundedCornerShape(14.dp)
                            )

                            if (!errorMessage.isNullOrBlank()) {
                                Text(
                                    text = errorMessage,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = NeonRed,
                                    modifier = Modifier.testTag("vip_gate_error")
                                )
                            }

                            Button(
                                onClick = { onActivateKey(keyInput) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("vip_activate_button"),
                                shape = RoundedCornerShape(26.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = VipGold,
                                    contentColor = OwnerCanvasBg
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VerifiedUser,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.vip_activate_button),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }

                            if (!policy.vipOnlyMode && !policy.maintenanceEnabled && !versionBlocked && !isDeviceBlocked) {
                                OutlinedButton(
                                    onClick = onContinueFreeConsole,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp)
                                        .testTag("vip_continue_free_button"),
                                    shape = RoundedCornerShape(24.dp),
                                    border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.65f)),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonCyan)
                                ) {
                                    Text(stringResource(R.string.vip_continue_free_button))
                                }
                            }
                        }
                    }

                    // Daily Free VIP Key Drop Telegram Card
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                val url = SandboxConfig.normalizeTelegramUrl(policy.telegramChannelUrl)
                                if (url.isBlank()) {
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.maintenance_no_link_toast),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                        )
                                    }
                                }
                            }
                            .testTag("vip_telegram_drop_banner"),
                        shape = RoundedCornerShape(16.dp),
                        color = SurfaceConsole,
                        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Campaign,
                                contentDescription = null,
                                tint = NeonCyan,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = policy.freeDropBannerTitle.ifBlank { "Daily Free VIP Key Drop" },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = NeonCyan
                                )
                                Text(
                                    text = policy.freeDropBannerSubtitle.ifBlank {
                                        "Daily fresh VIP keys posted inside our Official Telegram Channel!"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // VIP LOUNGE SYSTEM PERKS header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.vip_perks_header),
                            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.4.sp),
                            color = VipGold
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = VipGoldBg,
                            border = BorderStroke(1.dp, VipGold.copy(alpha = 0.65f))
                        ) {
                            Text(
                                text = stringResource(R.string.vip_pro_tier_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = VipGold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }

                    // 2x2 Perks Grid
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        VipPerkCard(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Filled.RocketLaunch,
                            accent = VipGold,
                            iconBg = VipGoldBg,
                            title = stringResource(R.string.vip_perk_priority_title),
                            desc = stringResource(R.string.vip_perk_priority_desc)
                        )
                        VipPerkCard(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Filled.AutoAwesome,
                            accent = NeonCyan,
                            iconBg = PillCyanBg,
                            title = stringResource(R.string.vip_perk_royal_title),
                            desc = stringResource(R.string.vip_perk_royal_desc)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        VipPerkCard(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Filled.Bolt,
                            accent = NeonGreen,
                            iconBg = PillGreenBg,
                            title = stringResource(R.string.vip_perk_macro_title),
                            desc = stringResource(R.string.vip_perk_macro_desc)
                        )
                        VipPerkCard(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Filled.Shield,
                            accent = NeonPurple,
                            iconBg = PillPurpleBg,
                            title = stringResource(R.string.vip_perk_binding_title),
                            desc = stringResource(R.string.vip_perk_binding_desc)
                        )
                    }

                    // Sync Status Pill at bottom
                    OutlinedButton(
                        onClick = onSyncStatus,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("vip_sync_status_button"),
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.5f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonCyan)
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = NeonCyan,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.cd_sync_status),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.vip_sync_status_button),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NeonWingsBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height * 0.56f
        val span = size.width * 0.44f
        val wingLines = 6
        for (i in 0 until wingLines) {
            val t = i / (wingLines - 1f)
            val color = Color(
                red = NeonCyan.red + (NeonPink.red - NeonCyan.red) * t,
                green = NeonCyan.green + (NeonPink.green - NeonCyan.green) * t,
                blue = NeonCyan.blue + (NeonPink.blue - NeonCyan.blue) * t,
                alpha = 0.45f - i * 0.04f
            )
            val endY = size.height * (0.12f + i * 0.13f)
            val endXDelta = span * (1f - i * 0.08f)
            // Left wing feather ray
            val leftPath = Path().apply {
                moveTo(cx - 34.dp.toPx(), cy)
                lineTo(cx - endXDelta, endY)
            }
            drawPath(leftPath, color = color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.2f, cap = StrokeCap.Round))
            // Right wing feather ray
            val rightPath = Path().apply {
                moveTo(cx + 34.dp.toPx(), cy)
                lineTo(cx + endXDelta, endY)
            }
            drawPath(rightPath, color = color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.2f, cap = StrokeCap.Round))
        }
    }
}

@Composable
private fun VipPerkCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    accent: Color,
    iconBg: Color,
    title: String,
    desc: String
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = OwnerSectionBg,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(iconBg)
                    .border(1.dp, accent.copy(alpha = 0.6f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(17.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = desc,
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
private fun StatusLockBanner(
    icon: ImageVector,
    accent: Color,
    bg: Color,
    title: String,
    body: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(1.dp, accent)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge, color = accent)
                Text(body, style = MaterialTheme.typography.labelSmall, color = TextPrimary)
            }
        }
    }
}
