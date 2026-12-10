package com.example.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.remote.AdminControlPolicy
import com.example.ui.theme.BorderSubtle
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonRed
import com.example.ui.theme.OwnerCanvasBg
import com.example.ui.theme.OwnerCardBg
import com.example.ui.theme.OwnerSectionBg
import com.example.ui.theme.PillGreenBg
import com.example.ui.theme.PillRedBg
import com.example.ui.theme.SurfaceConsole
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VipGold
import com.example.ui.theme.VipGoldBg

@Composable
fun AdminTgBotTab(
    policy: AdminControlPolicy,
    isBotRunning: Boolean,
    failoverStatus: String,
    botStatusMessage: String?,
    latestGeneratedKey: String?,
    onVerifyAndSaveToken: (String) -> Unit,
    onToggleBotRunning: (Boolean) -> Unit,
    onPolicyChanged: (AdminControlPolicy) -> Unit,
    onQuickGenerateAndSend: (targetChatId: String?) -> Unit,
    onAddAdminChatId: (Long) -> Unit,
    onRemoveAdminChatId: (Long) -> Unit,
    onSendAdminPanel: (Long) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var tokenInput by remember(policy.telegramBotTokenEnc) { mutableStateOf(policy.decodedBotToken()) }
    var showToken by remember { mutableStateOf(false) }

    var sendTargetChat by remember { mutableStateOf("") }
    var addAdminChatInput by remember { mutableStateOf("") }
    var webhookInput by remember(policy.webhookEndpointEnc) { mutableStateOf(policy.decodedWebhookEndpoint()) }

    // Customizable Bot Policy state
    var userDurationValue by remember(policy.userAllowedDurationMinutes) {
        val mins = policy.userAllowedDurationMinutes
        mutableStateOf(
            when {
                mins >= 1440L && mins % 1440L == 0L -> (mins / 1440L).toString()
                mins >= 60L && mins % 60L == 0L -> (mins / 60L).toString()
                else -> mins.toString()
            }
        )
    }
    var userDurationUnitIdx by remember(policy.userAllowedDurationMinutes) {
        val mins = policy.userAllowedDurationMinutes
        mutableIntStateOf(
            when {
                mins >= 1440L && mins % 1440L == 0L -> 2
                mins >= 60L && mins % 60L == 0L -> 1
                else -> 0
            }
        )
    }
    var userMaxDevs by remember(policy.userMaxDevices) { mutableIntStateOf(policy.userMaxDevices) }
    var userMaxKeys by remember(policy.userMaxKeysPerUser) { mutableIntStateOf(policy.userMaxKeysPerUser) }
    var allowSelfReset by remember(policy.allowUserKeyReset) { mutableStateOf(policy.allowUserKeyReset) }
    var maxResetsPerKey by remember(policy.userMaxResetsPerKey) { mutableIntStateOf(policy.userMaxResetsPerKey) }
    var keyPrefix by remember(policy.keyPrefix) { mutableStateOf(policy.keyPrefix) }
    var welcomeMsg by remember(policy.botWelcomeMessage) { mutableStateOf(policy.botWelcomeMessage) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. TELEGRAM BOT ENGINE card (Screenshot 4)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = OwnerCardBg,
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.SmartToy, contentDescription = null, tint = VipGold)
                        Text(
                            text = "TELEGRAM BOT ENGINE",
                            style = MaterialTheme.typography.titleSmall.copy(letterSpacing = 0.8.sp),
                            color = NeonCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (policy.telegramBotUsername.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = PillGreenBg,
                            border = BorderStroke(1.dp, NeonGreen.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = "@${policy.telegramBotUsername.uppercase()}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = NeonGreen,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                Text(
                    text = "Paste your @BotFather token to auto-issue SR-GAMER-XXXXX keys, enable self-reset with limits, and manage maintenance directly from Telegram.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )

                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tg_bot_token_input"),
                    label = { Text("Telegram Bot Token (from @BotFather)") },
                    singleLine = true,
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                imageVector = if (showToken) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                                contentDescription = stringResource(R.string.cd_toggle_visibility),
                                tint = TextSecondary
                            )
                        }
                    },
                    colors = tgFieldColors(),
                    shape = RoundedCornerShape(14.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onVerifyAndSaveToken(tokenInput) },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("tg_verify_save_btn"),
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = VipGold, contentColor = OwnerCanvasBg)
                    ) {
                        Text("VERIFY & SAVE", fontWeight = FontWeight.Bold)
                    }

                    OutlinedButton(
                        onClick = { onToggleBotRunning(!isBotRunning) },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("tg_start_stop_btn"),
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.2.dp, if (isBotRunning) NeonRed else NeonGreen),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (isBotRunning) PillRedBg else PillGreenBg,
                            contentColor = if (isBotRunning) NeonRed else NeonGreen
                        )
                    ) {
                        Icon(
                            imageVector = if (isBotRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (isBotRunning) "STOP BOT" else "START BOT", fontWeight = FontWeight.Bold)
                    }
                }

                // Failover Status Pill
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = SurfaceConsole,
                    border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isBotRunning) NeonCyan else TextSecondary)
                        )
                        Text(
                            text = failoverStatus,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = if (isBotRunning) NeonCyan else TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Multi-Device Auto-Failover",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary
                        )
                        Text(
                            text = "Keeps bot alive in background service. If this device goes offline, another running device auto-takes over cleanly without duplicate replies.",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = policy.multiDeviceFailover,
                        onCheckedChange = { onPolicyChanged(policy.copy(multiDeviceFailover = it)) },
                        colors = SwitchDefaults.colors(checkedThumbColor = OwnerCanvasBg, checkedTrackColor = NeonCyan)
                    )
                }

                if (!botStatusMessage.isNullOrBlank()) {
                    Text(
                        text = botStatusMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = NeonGreen
                    )
                }
            }
        }

        // 2. ANIMATED AUTO KEY GENERATOR card (Screenshot 4)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = OwnerCardBg,
            border = BorderStroke(1.2.dp, NeonCyan.copy(alpha = 0.6f))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Filled.Bolt, contentDescription = null, tint = VipGold, modifier = Modifier.size(18.dp))
                    Text(
                        text = "ANIMATED AUTO KEY GENERATOR",
                        style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 1.sp),
                        color = NeonCyan
                    )
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            val keyText = latestGeneratedKey ?: "${policy.keyPrefix}-••••••"
                            if (latestGeneratedKey != null) {
                                clipboard.setText(AnnotatedString(keyText))
                                Toast.makeText(context, "Copied $keyText", Toast.LENGTH_SHORT).show()
                            } else {
                                onQuickGenerateAndSend(sendTargetChat.takeIf { it.isNotBlank() })
                            }
                        },
                    shape = RoundedCornerShape(12.dp),
                    color = OwnerCanvasBg,
                    border = BorderStroke(1.dp, NeonGreen.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        AnimatedContent(
                            targetState = latestGeneratedKey ?: "${policy.keyPrefix}-••••••",
                            label = "animated_key_preview"
                        ) { code ->
                            Text(
                                text = code,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    letterSpacing = 1.6.sp
                                ),
                                color = NeonGreen
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.cd_copy),
                            tint = NeonCyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = sendTargetChat,
                        onValueChange = { txt -> sendTargetChat = txt.filter { it.isDigit() || it == '-' } },
                        modifier = Modifier.weight(1f),
                        label = { Text("Send Key to Chat ID (optional)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = tgFieldColors(),
                        shape = RoundedCornerShape(12.dp)
                    )
                    Button(
                        onClick = { onQuickGenerateAndSend(sendTargetChat.takeIf { it.isNotBlank() }) },
                        modifier = Modifier
                            .height(50.dp)
                            .testTag("tg_quick_generate_send_btn"),
                        colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = OwnerCanvasBg)
                    ) {
                        Text("Generate", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 3. CUSTOMIZE USER BOT POLICY card (Screenshot 5)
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
                Text(
                    text = "BOT USER KEY QUOTA & POLICY",
                    style = MaterialTheme.typography.labelLarge,
                    color = NeonCyan
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = userDurationValue,
                        onValueChange = { txt -> userDurationValue = txt.filter { it.isDigit() } },
                        modifier = Modifier.weight(1f),
                        label = { Text("User Key Duration") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = tgFieldColors()
                    )
                    listOf("Min", "Hr", "Day").forEachIndexed { idx, lbl ->
                        SelectorChip(
                            label = lbl,
                            selected = userDurationUnitIdx == idx,
                            onClick = { userDurationUnitIdx = idx }
                        )
                    }
                }

                Text("Max Devices per User Key", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 3, 5).forEach { cnt ->
                        SelectorChip("$cnt Dev", userMaxDevs == cnt, { userMaxDevs = cnt })
                    }
                }

                Text("Max Keys per Telegram User", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 3, 5).forEach { cnt ->
                        SelectorChip("$cnt Key", userMaxKeys == cnt, { userMaxKeys = cnt })
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Allow User Key Self-Reset", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Text("Users can tap Reset My Key in Telegram bot up to $maxResetsPerKey time(s)", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                    }
                    Switch(
                        checked = allowSelfReset,
                        onCheckedChange = { allowSelfReset = it },
                        modifier = Modifier.testTag("tg_allow_user_reset_switch"),
                        colors = SwitchDefaults.colors(checkedThumbColor = OwnerCanvasBg, checkedTrackColor = NeonCyan)
                    )
                }

                if (allowSelfReset) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(1, 3, 5, 10).forEach { quota ->
                            SelectorChip("${quota}x Reset", maxResetsPerKey == quota, { maxResetsPerKey = quota })
                        }
                    }
                }

                OutlinedTextField(
                    value = keyPrefix,
                    onValueChange = { keyPrefix = it.uppercase() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Bot Key Prefix (e.g. SR-GAMER)") },
                    singleLine = true,
                    colors = tgFieldColors()
                )

                OutlinedTextField(
                    value = welcomeMsg,
                    onValueChange = { welcomeMsg = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tg_welcome_msg_input"),
                    label = { Text("Bot Welcome Message") },
                    minLines = 2,
                    maxLines = 4,
                    colors = tgFieldColors()
                )

                Button(
                    onClick = {
                        val rawDur = (userDurationValue.toLongOrNull() ?: 1L).coerceAtLeast(1L)
                        val mul = when (userDurationUnitIdx) {
                            1 -> 60L
                            2 -> 1440L
                            else -> 1L
                        }
                        onPolicyChanged(
                            policy.copy(
                                userAllowedDurationMinutes = rawDur * mul,
                                userMaxDevices = userMaxDevs,
                                userMaxKeysPerUser = userMaxKeys,
                                allowUserKeyReset = allowSelfReset,
                                userMaxResetsPerKey = maxResetsPerKey,
                                keyPrefix = keyPrefix.ifBlank { "SR-GAMER" },
                                botWelcomeMessage = welcomeMsg.ifBlank { AdminControlPolicy.DEFAULT_BOT_WELCOME }
                            )
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("tg_save_policy_btn"),
                    shape = RoundedCornerShape(25.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = NeonCyan, contentColor = OwnerCanvasBg)
                ) {
                    Text("SAVE BOT POLICY TO CLOUD VAULT", fontWeight = FontWeight.Bold)
                }
            }
        }

        // 4. TELEGRAM BOT ADMINS (CHAT ID) card (Screenshot 2 & 5)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = OwnerCardBg,
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "TELEGRAM BOT ADMINS (CHAT ID)",
                    style = MaterialTheme.typography.titleSmall.copy(letterSpacing = 0.8.sp),
                    color = NeonCyan
                )
                Text(
                    text = "Any Chat ID added here can tap /admin in Telegram to toggle Maintenance Mode, update Telegram channel link, toggle Key Gen/Reset, generate keys, or broadcast announcements.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = addAdminChatInput,
                        onValueChange = { txt -> addAdminChatInput = txt.filter { it.isDigit() || it == '-' } },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tg_admin_chat_id_input"),
                        label = { Text("Numeric Chat ID (e.g. 123456789)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = tgFieldColors(),
                        shape = RoundedCornerShape(14.dp)
                    )
                    IconButton(
                        onClick = {
                            val parsed = addAdminChatInput.toLongOrNull()
                            if (parsed != null) {
                                onAddAdminChatId(parsed)
                                addAdminChatInput = ""
                            } else {
                                Toast.makeText(context, "Enter a valid numeric Chat ID", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(NeonCyan)
                            .testTag("tg_add_admin_chat_btn")
                    ) {
                        Icon(Icons.Filled.PersonAdd, contentDescription = "Add Admin Chat ID", tint = OwnerCanvasBg)
                    }
                }

                policy.adminChatIds.forEach { chatId ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = OwnerSectionBg,
                        border = BorderStroke(1.dp, BorderSubtle)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Filled.Shield, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(18.dp))
                            Text(
                                text = chatId.toString(),
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onSendAdminPanel(chatId) }
                                    .testTag("tg_send_panel_$chatId"),
                                shape = RoundedCornerShape(16.dp),
                                color = OwnerCanvasBg,
                                border = BorderStroke(1.dp, VipGold.copy(alpha = 0.6f))
                            ) {
                                Text(
                                    text = "Send Panel",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = VipGold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                            IconButton(
                                onClick = { onRemoveAdminChatId(chatId) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.cd_delete), tint = NeonRed, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        // 5. Optional HTTPS Webhook Endpoint
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = OwnerCardBg,
            border = BorderStroke(1.dp, VipGold.copy(alpha = 0.45f))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "CUSTOM WEBHOOK ENDPOINT (OPTIONAL)",
                    style = MaterialTheme.typography.labelLarge,
                    color = VipGold
                )
                Text(
                    text = "Built-in Background Foreground Service keeps your bot online automatically with Multi-Device Auto-Failover. Optionally save an encrypted HTTPS webhook endpoint here.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
                OutlinedTextField(
                    value = webhookInput,
                    onValueChange = { webhookInput = it.trim() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Encrypted Webhook Endpoint (HTTPS)") },
                    singleLine = true,
                    colors = tgFieldColors(),
                    shape = RoundedCornerShape(14.dp)
                )
                OutlinedButton(
                    onClick = { onPolicyChanged(policy.withWebhookEndpoint(webhookInput)) },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, VipGold),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = VipGold)
                ) {
                    Text("Save Encrypted Webhook")
                }
            }
        }
    }
}

@Composable
fun AdminFreePostTab(
    policy: AdminControlPolicy,
    onUpdateVipBanner: (title: String, subtitle: String, channelUrl: String) -> Unit,
    onPostFreeDrop: (target: String, title: String, body: String, includeKey: Boolean, devices: Int, minutes: Long, btnLabel: String, btnUrl: String) -> Unit
) {
    var channelTarget by remember(policy.telegramChannelUrl) { mutableStateOf(policy.telegramChannelUrl) }
    var postTitle by remember(policy.freeDropBannerTitle) { mutableStateOf(policy.freeDropBannerTitle) }
    var postBody by remember(policy.freeDropBannerSubtitle) { mutableStateOf(policy.freeDropBannerSubtitle) }
    var includeKey by remember { mutableStateOf(true) }
    var dropDevices by remember { mutableIntStateOf(5) }
    var dropHours by remember { mutableIntStateOf(24) }
    var btnLabel by remember { mutableStateOf("Join Official Channel") }
    var btnUrl by remember(policy.telegramChannelUrl) { mutableStateOf(policy.telegramChannelUrl) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = OwnerCardBg,
        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Filled.Campaign, contentDescription = null, tint = NeonCyan)
                Text("FREE VIP DROP & CHANNEL POST", style = MaterialTheme.typography.titleSmall, color = NeonCyan)
            }

            OutlinedTextField(
                value = channelTarget,
                onValueChange = { channelTarget = it.trim() },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("free_post_channel_input"),
                label = { Text("Target Telegram Channel (@channel or URL)") },
                singleLine = true,
                colors = tgFieldColors()
            )
            OutlinedTextField(
                value = postTitle,
                onValueChange = { postTitle = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Drop Title / VIP Gate Banner Title") },
                singleLine = true,
                colors = tgFieldColors()
            )
            OutlinedTextField(
                value = postBody,
                onValueChange = { postBody = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Announcement Text") },
                minLines = 2,
                maxLines = 4,
                colors = tgFieldColors()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-Generate & Attach VIP Key", style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                    Text("Includes fresh key synced to Firebase", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                }
                Switch(
                    checked = includeKey,
                    onCheckedChange = { includeKey = it },
                    colors = SwitchDefaults.colors(checkedThumbColor = OwnerCanvasBg, checkedTrackColor = VipGold)
                )
            }

            if (includeKey) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(1, 5, 10, 25).forEach { d -> SelectorChip("$d Dev", dropDevices == d, { dropDevices = d }) }
                    listOf(1, 6, 24, 168).forEach { h ->
                        val lbl = if (h >= 24) "${h / 24}d" else "${h}h"
                        SelectorChip(lbl, dropHours == h, { dropHours = h })
                    }
                }
            }

            OutlinedTextField(
                value = btnLabel,
                onValueChange = { btnLabel = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Inline Button Label") },
                singleLine = true,
                colors = tgFieldColors()
            )
            OutlinedTextField(
                value = btnUrl,
                onValueChange = { btnUrl = it.trim() },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Inline Button Link (https://t.me/...)") },
                singleLine = true,
                colors = tgFieldColors()
            )

            OutlinedButton(
                onClick = { onUpdateVipBanner(postTitle, postBody, channelTarget) },
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, VipGold),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = VipGold)
            ) {
                Text("Save Banner to VIP Gate Screen")
            }

            Button(
                onClick = {
                    onPostFreeDrop(
                        channelTarget,
                        postTitle,
                        postBody,
                        includeKey,
                        dropDevices,
                        dropHours * 60L,
                        btnLabel,
                        btnUrl.ifBlank { channelTarget }
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("free_post_send_btn"),
                shape = RoundedCornerShape(25.dp),
                colors = ButtonDefaults.buttonColors(containerColor = NeonCyan, contentColor = OwnerCanvasBg)
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("POST TO TELEGRAM NOW", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun tgFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = NeonCyan,
    unfocusedBorderColor = BorderSubtle,
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary
)
