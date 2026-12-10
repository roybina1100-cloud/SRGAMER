package com.example.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.EnhancedEncryption
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.SandboxConfig
import com.example.data.remote.AdminControlPolicy
import com.example.engine.VaultModuleInfo
import com.example.ui.theme.BorderSubtle
import com.example.ui.theme.NeonAmber
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonRed
import com.example.ui.theme.OwnerCanvasBg
import com.example.ui.theme.OwnerCardBg
import com.example.ui.theme.PillCyanBg
import com.example.ui.theme.PillGreenBg
import com.example.ui.theme.SurfaceConsole
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VipGold

@Composable
fun AdminSecurityTab(
    policy: AdminControlPolicy,
    vaultModules: List<VaultModuleInfo>,
    cloudAccountLabel: String?,
    isCloudSignedIn: Boolean,
    isRtdbConnected: Boolean,
    onPolicyChanged: (AdminControlPolicy) -> Unit,
    onReSealVault: () -> Unit,
    onConnectGoogle: () -> Unit,
    onSignOut: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Stealth Vault & Firebase Encryption Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = OwnerCardBg,
            border = BorderStroke(1.dp, if (policy.encryptionEnabled) NeonGreen.copy(alpha = 0.6f) else NeonAmber)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.EnhancedEncryption,
                        contentDescription = null,
                        tint = if (policy.encryptionEnabled) NeonGreen else NeonAmber
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "VAULT & FIREBASE ENCRYPTION",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = policy.encryptionEnabled,
                        onCheckedChange = { onPolicyChanged(policy.copy(encryptionEnabled = it)) },
                        modifier = Modifier.testTag("security_encryption_toggle"),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = OwnerCanvasBg,
                            checkedTrackColor = NeonGreen
                        )
                    )
                }

                Text(
                    text = if (policy.encryptionEnabled) {
                        "AES-256-GCM encryption is ACTIVE across ${vaultModules.size} vault module(s), Firebase RTDB policy/licenses, and local .sys_vault slots. Scripts still execute cleanly in memory."
                    } else {
                        "Encryption policy display switched to compatibility mode (storage blobs stay sealed with AES-256-GCM)."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )

                Button(
                    onClick = onReSealVault,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("security_reseal_vault_btn"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonCyan,
                        contentColor = OwnerCanvasBg
                    )
                ) {
                    Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("RE-SEAL & VERIFY ALL ENCRYPTED FILES", fontWeight = FontWeight.Bold)
                }
            }
        }

        // Cloud Database & Google Auth Status Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = OwnerCardBg,
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.CloudDone, contentDescription = null, tint = NeonCyan)
                    Text(
                        text = "FIREBASE CLOUD BACKEND",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = PillGreenBg,
                    border = BorderStroke(1.dp, NeonGreen.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = if (isRtdbConnected) {
                            "● Firebase RTDB (admin-panel-d48f2): CONNECTED"
                        } else {
                            "● Firebase RTDB: LOCAL CACHE FALLBACK"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isRtdbConnected) NeonGreen else NeonAmber,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                if (isCloudSignedIn) {
                    Text(
                        text = "Google Cloud Sync connected: ${cloudAccountLabel.orEmpty()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = NeonGreen
                    )
                    OutlinedButton(
                        onClick = onSignOut,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .testTag("security_google_sign_out_btn"),
                        border = BorderStroke(1.dp, NeonRed),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonRed)
                    ) {
                        Text(stringResource(R.string.auth_sign_out))
                    }
                } else {
                    Text(
                        text = "Optional: connect Google account for extra Firestore multi-device mirror.",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                    Button(
                        onClick = onConnectGoogle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("security_connect_google_btn"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PillCyanBg,
                            contentColor = NeonCyan
                        )
                    ) {
                        Icon(Icons.Filled.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.auth_connect_google), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun AdminStudioTab(
    policy: AdminControlPolicy,
    onSaveStudioPolicy: (AdminControlPolicy) -> Unit
) {
    var vipTitle by remember(policy.vipTitle) { mutableStateOf(policy.vipTitle) }
    var vipSubtitle by remember(policy.vipSubtitle) { mutableStateOf(policy.vipSubtitle) }
    var dropTitle by remember(policy.freeDropBannerTitle) { mutableStateOf(policy.freeDropBannerTitle) }
    var dropSubtitle by remember(policy.freeDropBannerSubtitle) { mutableStateOf(policy.freeDropBannerSubtitle) }
    var channelUrl by remember(policy.telegramChannelUrl) { mutableStateOf(policy.telegramChannelUrl) }
    var maintMsg by remember(policy.maintenanceMessage) { mutableStateOf(policy.maintenanceMessage) }
    var minVersion by remember(policy.minVersionCode) { mutableStateOf(policy.minVersionCode.toString()) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = OwnerCardBg,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Filled.Palette, contentDescription = null, tint = VipGold)
                Text(
                    text = "VIP GATE & CHANNEL CUSTOMIZATION",
                    style = MaterialTheme.typography.titleSmall,
                    color = VipGold
                )
            }

            OutlinedTextField(
                value = vipTitle,
                onValueChange = { vipTitle = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("VIP Screen Headline") },
                singleLine = true,
                colors = studioFieldColors()
            )
            OutlinedTextField(
                value = vipSubtitle,
                onValueChange = { vipSubtitle = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("VIP Screen Subtitle") },
                singleLine = true,
                colors = studioFieldColors()
            )
            OutlinedTextField(
                value = channelUrl,
                onValueChange = { channelUrl = it.trim() },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("studio_channel_url_input"),
                label = { Text(stringResource(R.string.admin_telegram_url_label)) },
                placeholder = { Text(stringResource(R.string.admin_telegram_url_hint)) },
                singleLine = true,
                colors = studioFieldColors()
            )
            OutlinedTextField(
                value = dropTitle,
                onValueChange = { dropTitle = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Telegram Banner Title") },
                singleLine = true,
                colors = studioFieldColors()
            )
            OutlinedTextField(
                value = dropSubtitle,
                onValueChange = { dropSubtitle = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Telegram Banner Subtitle") },
                singleLine = true,
                colors = studioFieldColors()
            )
            OutlinedTextField(
                value = maintMsg,
                onValueChange = { maintMsg = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.admin_maintenance_msg_label)) },
                minLines = 2,
                maxLines = 4,
                colors = studioFieldColors()
            )
            OutlinedTextField(
                value = minVersion,
                onValueChange = { txt -> minVersion = txt.filter { it.isDigit() } },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Force Update Minimum versionCode") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = studioFieldColors()
            )

            Button(
                onClick = {
                    onSaveStudioPolicy(
                        policy.copy(
                            vipTitle = vipTitle.ifBlank { "Fully VIP Access" },
                            vipSubtitle = vipSubtitle.ifBlank { "Server-Verified Multi-Day VIP License" },
                            freeDropBannerTitle = dropTitle.ifBlank { "Daily Free VIP Key Drop" },
                            freeDropBannerSubtitle = dropSubtitle.ifBlank {
                                "Daily fresh VIP keys posted inside our Official Telegram Channel!"
                            },
                            telegramChannelUrl = channelUrl,
                            maintenanceMessage = maintMsg.ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE },
                            minVersionCode = (minVersion.toIntOrNull() ?: 1).coerceAtLeast(1)
                        )
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("studio_save_policy_btn"),
                shape = RoundedCornerShape(25.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonCyan,
                    contentColor = OwnerCanvasBg
                )
            ) {
                Text(stringResource(R.string.admin_save_maintenance), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun studioFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = NeonCyan,
    unfocusedBorderColor = BorderSubtle,
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary
)
