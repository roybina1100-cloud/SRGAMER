package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "sr_termhost_prefs")

data class SandboxConfig(
    val region: String = "IND",
    val botCount: Int = 8,
    val guildId: String = "3057112074",
    val autoFallback: Boolean = true,
    val proxyMode: String = "AUTO",
    val customProxy: String = ""
)

class AppPreferences(private val context: Context) {

    private object Keys {
        val ACTIVE_LICENSE_KEY = stringPreferencesKey("active_license_key")
        val FALLBACK_DEVICE_ID = stringPreferencesKey("fallback_device_id")
        val REGION = stringPreferencesKey("sandbox_region")
        val BOT_COUNT = intPreferencesKey("sandbox_bot_count")
        val GUILD_ID = stringPreferencesKey("sandbox_guild_id")
        val AUTO_FALLBACK = booleanPreferencesKey("sandbox_auto_fallback")
        val PROXY_MODE = stringPreferencesKey("sandbox_proxy_mode")
        val CUSTOM_PROXY = stringPreferencesKey("sandbox_custom_proxy")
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
            proxyMode = prefs[Keys.PROXY_MODE] ?: "AUTO",
            customProxy = prefs[Keys.CUSTOM_PROXY] ?: ""
        )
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
            prefs[Keys.PROXY_MODE] = config.proxyMode.uppercase().ifBlank { "AUTO" }
            prefs[Keys.CUSTOM_PROXY] = config.customProxy.trim()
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
