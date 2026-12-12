package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.remote.AdminControlPolicy
import com.example.data.remote.RealtimeVaultSyncRepository
import com.example.security.VaultCipher
import com.google.gson.Gson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "sr_termhost_prefs")

data class SandboxConfig(
    val region: String = "IND",
    val botCount: Int = 8,
    val guildId: String = "3057112074",
    val autoFallback: Boolean = true,
    val bypassEnabled: Boolean = true,
    val proxyMode: String = "DIRECT",
    val customProxy: String = "",
    val maintenanceEnabled: Boolean = false,
    val telegramChannelUrl: String = "",
    val maintenanceMessage: String = DEFAULT_MAINTENANCE_MESSAGE
) {
    companion object {
        const val DEFAULT_MAINTENANCE_MESSAGE =
            "Server maintenance in progress. Please join our Telegram channel for updates and latest releases."

        fun normalizeTelegramUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return when {
                trimmed.startsWith("https://", ignoreCase = true) ||
                    trimmed.startsWith("http://", ignoreCase = true) -> trimmed
                trimmed.startsWith("tg://", ignoreCase = true) -> trimmed
                trimmed.startsWith("@") -> "https://t.me/${trimmed.removePrefix("@")}"
                trimmed.startsWith("t.me/", ignoreCase = true) ||
                    trimmed.startsWith("telegram.me/", ignoreCase = true) -> "https://$trimmed"
                else -> "https://t.me/$trimmed"
            }
        }
    }
}

class AppPreferences(private val context: Context) {

    private val gson = RealtimeVaultSyncRepository.createConfiguredGson()

    private object Keys {
        val ACTIVE_LICENSE_KEY = stringPreferencesKey("active_license_key")
        val FALLBACK_DEVICE_ID = stringPreferencesKey("fallback_device_id")
        val REGION = stringPreferencesKey("sandbox_region")
        val BOT_COUNT = intPreferencesKey("sandbox_bot_count")
        val GUILD_ID = stringPreferencesKey("sandbox_guild_id")
        val AUTO_FALLBACK = booleanPreferencesKey("sandbox_auto_fallback")
        val BYPASS_ENABLED = booleanPreferencesKey("sandbox_bypass_enabled")
        val PROXY_MODE = stringPreferencesKey("sandbox_proxy_mode")
        val CUSTOM_PROXY = stringPreferencesKey("sandbox_custom_proxy")
        val MAINTENANCE_ENABLED = booleanPreferencesKey("sandbox_maintenance_enabled")
        val TELEGRAM_CHANNEL_URL = stringPreferencesKey("sandbox_telegram_url")
        val MAINTENANCE_MESSAGE = stringPreferencesKey("sandbox_maintenance_message")
        val ADMIN_POLICY_ENC = stringPreferencesKey("admin_control_policy_enc")
    }

    val activeLicenseKeyFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[Keys.ACTIVE_LICENSE_KEY]
    }

    val sandboxConfigFlow: Flow<SandboxConfig> = context.dataStore.data.map { prefs ->
        SandboxConfig(
            region = prefs[Keys.REGION] ?: "IND",
            botCount = (prefs[Keys.BOT_COUNT] ?: 8).coerceIn(1, 25),
            guildId = prefs[Keys.GUILD_ID] ?: "3057112074",
            autoFallback = prefs[Keys.AUTO_FALLBACK] ?: true,
            bypassEnabled = prefs[Keys.BYPASS_ENABLED] ?: true,
            proxyMode = prefs[Keys.PROXY_MODE] ?: "DIRECT",
            customProxy = prefs[Keys.CUSTOM_PROXY] ?: "",
            maintenanceEnabled = prefs[Keys.MAINTENANCE_ENABLED] ?: false,
            telegramChannelUrl = prefs[Keys.TELEGRAM_CHANNEL_URL] ?: "",
            maintenanceMessage = prefs[Keys.MAINTENANCE_MESSAGE]
                ?.ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE }
                ?: SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE
        )
    }

    val adminPolicyFlow: Flow<AdminControlPolicy> = context.dataStore.data.map { prefs ->
        val raw = prefs[Keys.ADMIN_POLICY_ENC].orEmpty()
        if (raw.isBlank()) {
            AdminControlPolicy()
        } else {
            runCatching {
                val json = VaultCipher.decryptText(raw)
                gson.fromJson(json, AdminControlPolicy::class.java) ?: AdminControlPolicy()
            }.getOrDefault(AdminControlPolicy())
        }
    }

    suspend fun saveAdminPolicy(policy: AdminControlPolicy) {
        val json = gson.toJson(policy)
        val encrypted = VaultCipher.encryptText(json)
        context.dataStore.edit { prefs ->
            prefs[Keys.ADMIN_POLICY_ENC] = encrypted
            prefs[Keys.MAINTENANCE_ENABLED] = policy.maintenanceEnabled
            prefs[Keys.TELEGRAM_CHANNEL_URL] = policy.telegramChannelUrl.trim()
            prefs[Keys.MAINTENANCE_MESSAGE] = policy.maintenanceMessage.trim()
                .ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE }
        }
    }

    suspend fun setActiveLicenseKey(keyCode: String?) {
        context.dataStore.edit { prefs ->
            if (keyCode.isNullOrBlank()) {
                prefs.remove(Keys.ACTIVE_LICENSE_KEY)
            } else {
                prefs[Keys.ACTIVE_LICENSE_KEY] = keyCode
            }
        }
    }

    suspend fun saveSandboxConfig(config: SandboxConfig) {
        context.dataStore.edit { prefs ->
            prefs[Keys.REGION] = config.region.uppercase().ifBlank { "IND" }
            prefs[Keys.BOT_COUNT] = config.botCount.coerceIn(1, 25)
            prefs[Keys.GUILD_ID] = config.guildId.trim().ifBlank { "3057112074" }
            prefs[Keys.AUTO_FALLBACK] = config.autoFallback
            prefs[Keys.BYPASS_ENABLED] = config.bypassEnabled
            prefs[Keys.PROXY_MODE] = config.proxyMode.uppercase().ifBlank { "DIRECT" }
            prefs[Keys.CUSTOM_PROXY] = config.customProxy.trim()
            prefs[Keys.MAINTENANCE_ENABLED] = config.maintenanceEnabled
            prefs[Keys.TELEGRAM_CHANNEL_URL] = config.telegramChannelUrl.trim()
            prefs[Keys.MAINTENANCE_MESSAGE] = config.maintenanceMessage.trim()
                .ifBlank { SandboxConfig.DEFAULT_MAINTENANCE_MESSAGE }
        }
    }

    suspend fun getOrCreateFallbackDeviceId(): String {
        var result = ""
        context.dataStore.edit { prefs ->
            val existing = prefs[Keys.FALLBACK_DEVICE_ID]
            if (!existing.isNullOrBlank()) {
                result = existing
            } else {
                val created = "dev-${UUID.randomUUID().toString().take(12)}"
                prefs[Keys.FALLBACK_DEVICE_ID] = created
                result = created
            }
        }
        return result
    }
}
