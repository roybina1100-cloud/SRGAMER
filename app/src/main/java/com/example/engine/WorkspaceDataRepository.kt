package com.example.engine

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class BotAccount(
    val uid: String,
    val password: String,
    val accountId: String,
    val name: String,
    val region: String,
    val server: String,
    val level: Int,
    val ip: String,
    val deviceId: String,
    val jwtToken: String,
    val clanId: String,
    val functionalAddr: String = "",
    val informationalAddr: String = "",
    val serverUrl: String = "",
    val accessToken: String = "",
    val aesAkHex: String = "",
    val ivIHex: String = "",
    val serverTime: Long = 0L,
    val bio: String = "",
    val sourceLabel: String = "VERIFIED POOL"
)

data class ClanGlorySummary(
    val clanId: String,
    val initialTotalGlory: Long,
    val latestTotalGlory: Long,
    val weeklyGlory: Long,
    val weeklyGained: Long,
    val totalGained: Long,
    val lastUpdatedTime: String,
    val entryCount: Int
)

data class GlorySnapshot(
    val totalGlory: Long,
    val updatedAt: String
)

data class DeviceProfile(
    val uniqueDeviceId: String,
    val clientIp: String,
    val brand: String,
    val model: String,
    val gpuRenderer: String,
    val gpuVersion: String,
    val systemSoftware: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val screenDpi: String,
    val memoryMb: Int,
    val processorDetails: String
) {
    val fullModelName: String
        get() = if (brand.isBlank() || model.lowercase().startsWith(brand.lowercase())) {
            model.trim()
        } else {
            "${brand.trim()} ${model.trim()}"
        }
}

private data class CachedTokenEntry(
    val functionalAddr: String = "",
    val informationalAddr: String = "",
    val serverUrl: String = "",
    val jwtToken: String = "",
    val accessToken: String = "",
    val aesAkHex: String = "",
    val ivIHex: String = "",
    val serverTime: Long = 0L,
    val level: Int = 0
)

class WorkspaceDataRepository(private val provisioner: WorkspaceProvisioner) {

    suspend fun loadAccounts(): List<BotAccount> = withContext(Dispatchers.IO) {
        val accJson = provisioner.readWorkspaceFile("accounts.json") ?: return@withContext emptyList()
        val cacheMap = loadTokenCacheMap()

        runCatching {
            val arr = JSONArray(accJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val uid = obj.optString("uid").trim()
                    val password = obj.optString("password").trim()
                    if (uid.isEmpty() || password.isEmpty()) continue
                    val cached = cacheMap[uid]
                    val reg = obj.optString("region", "IND").uppercase().ifBlank { "IND" }
                    add(
                        BotAccount(
                            uid = uid,
                            password = password,
                            accountId = obj.optString("account_id", uid).ifBlank { uid },
                            name = obj.optString("name", obj.optString("nickname", "SR_$uid")),
                            region = reg,
                            server = obj.optString("server", if (reg == "IND") "INDIA" else "BANGLADESH"),
                            level = obj.optInt("level", cached?.level?.takeIf { it > 0 } ?: 2),
                            ip = obj.optString("ip", "106.200.167.136"),
                            deviceId = obj.optString("device_id", ""),
                            jwtToken = obj.optString("jwt_token", "").ifBlank { cached?.jwtToken.orEmpty() },
                            clanId = obj.optString("clan_id", "3057112074"),
                            functionalAddr = obj.optString("functional_addrs", "")
                                .ifBlank { cached?.functionalAddr.orEmpty() }
                                .ifBlank { "202.81.106.94:39699" },
                            informationalAddr = obj.optString("informational_addrs", "")
                                .ifBlank { cached?.informationalAddr.orEmpty() }
                                .ifBlank { "202.81.106.13:39801" },
                            serverUrl = obj.optString("server_url", "")
                                .ifBlank { cached?.serverUrl.orEmpty() },
                            accessToken = obj.optString("access_token", "")
                                .ifBlank { cached?.accessToken.orEmpty() },
                            aesAkHex = obj.optString("aes_ak", "")
                                .ifBlank { cached?.aesAkHex.orEmpty() },
                            ivIHex = obj.optString("iv_i", "")
                                .ifBlank { cached?.ivIHex.orEmpty() },
                            serverTime = obj.optLong("server_time", cached?.serverTime ?: 0L),
                            bio = obj.optString("bio", "")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun extractHexField(entry: JSONObject, key: String): String {
        val raw = entry.opt(key)
        return when (raw) {
            is String -> raw.trim()
            is JSONObject -> raw.optString("__bytes_hex__", "").trim()
            else -> ""
        }
    }

    private fun loadTokenCacheMap(): Map<String, CachedTokenEntry> {
        val tokenJson = provisioner.readWorkspaceFile("token_cache.json") ?: return emptyMap()
        return runCatching {
            val root = JSONObject(tokenJson)
            buildMap {
                val keys = root.keys()
                while (keys.hasNext()) {
                    val uid = keys.next()
                    val entry = root.optJSONObject(uid) ?: continue
                    put(
                        uid,
                        CachedTokenEntry(
                            functionalAddr = entry.optString("functional_addrs", ""),
                            informationalAddr = entry.optString("informational_addrs", ""),
                            serverUrl = entry.optString("server_url", ""),
                            jwtToken = entry.optString("token", entry.optString("jwt_token", "")),
                            accessToken = entry.optString("access_token", ""),
                            aesAkHex = extractHexField(entry, "aes_ak"),
                            ivIHex = extractHexField(entry, "iv_i"),
                            serverTime = entry.optLong("server_time", 0L),
                            level = entry.optInt("level", 0)
                        )
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    suspend fun upsertAccount(account: BotAccount): Unit = withContext(Dispatchers.IO) {
        runCatching {
            val existing = provisioner.readWorkspaceFile("accounts.json")
            val arr = if (!existing.isNullOrBlank()) JSONArray(existing) else JSONArray()
            var targetIdx = -1
            for (i in 0 until arr.length()) {
                if (arr.optJSONObject(i)?.optString("uid") == account.uid) {
                    targetIdx = i
                    break
                }
            }
            val obj = JSONObject().apply {
                put("uid", account.uid)
                put("password", account.password)
                put("account_id", account.accountId)
                put("name", account.name)
                put("region", account.region)
                put("server", account.server)
                put("level", account.level)
                put("ip", account.ip)
                put("device_id", account.deviceId)
                put("jwt_token", account.jwtToken)
                put("clan_id", account.clanId)
                if (account.functionalAddr.isNotBlank()) put("functional_addrs", account.functionalAddr)
                if (account.informationalAddr.isNotBlank()) put("informational_addrs", account.informationalAddr)
                if (account.serverUrl.isNotBlank()) put("server_url", account.serverUrl)
                if (account.accessToken.isNotBlank()) put("access_token", account.accessToken)
                if (account.aesAkHex.isNotBlank()) put("aes_ak", account.aesAkHex)
                if (account.ivIHex.isNotBlank()) put("iv_i", account.ivIHex)
                if (account.serverTime > 0L) put("server_time", account.serverTime)
                if (account.bio.isNotBlank()) put("bio", account.bio)
            }
            if (targetIdx >= 0) {
                arr.put(targetIdx, obj)
            } else {
                arr.put(obj)
            }
            provisioner.writeWorkspaceFile("accounts.json", arr.toString(2))
        }
    }

    suspend fun appendNewAccount(account: BotAccount): Unit = upsertAccount(account)

    suspend fun saveTokenCacheEntry(account: BotAccount): Unit = withContext(Dispatchers.IO) {
        runCatching {
            val raw = provisioner.readWorkspaceFile("token_cache.json")
            val root = if (!raw.isNullOrBlank()) JSONObject(raw) else JSONObject()
            val entry = JSONObject().apply {
                put("account_id", account.accountId)
                put("nickname", account.name)
                put("region", account.region)
                put("level", account.level)
                put("token", account.jwtToken)
                put("server_url", account.serverUrl.ifBlank { "https://clientbp.ppmainecoonghj.com" })
                put("functional_addrs", account.functionalAddr.ifBlank { "202.81.106.94:39699" })
                put("informational_addrs", account.informationalAddr.ifBlank { "202.81.106.13:39801" })
                put("access_token", account.accessToken)
                put("server_time", account.serverTime)
                if (account.aesAkHex.isNotBlank()) {
                    put("aes_ak", JSONObject().put("__bytes_hex__", account.aesAkHex))
                }
                if (account.ivIHex.isNotBlank()) {
                    put("iv_i", JSONObject().put("__bytes_hex__", account.ivIHex))
                }
                put("cached_at", System.currentTimeMillis() / 1000.0)
            }
            root.put(account.uid, entry)
            provisioner.writeWorkspaceFile("token_cache.json", root.toString(2))
        }
    }

    suspend fun loadDeviceProfile(uid: String): DeviceProfile? = withContext(Dispatchers.IO) {
        val raw = provisioner.readWorkspaceFile("devices.json") ?: return@withContext null
        runCatching {
            val root = JSONObject(raw)
            val entry = root.optJSONObject(uid) ?: return@withContext null
            val model = entry.optString("model").trim()
            val devId = entry.optString("unique_device_id").trim()
            if (model.isEmpty() || devId.isEmpty()) return@withContext null
            val brand = entry.optString("brand", model.substringBefore(" "))
            val sw = entry.optInt("screen_width", 2400).coerceAtLeast(720)
            val sh = entry.optInt("screen_height", 1080).coerceAtLeast(720)
            DeviceProfile(
                uniqueDeviceId = devId,
                clientIp = entry.optString("client_ip", ""),
                brand = brand,
                model = model,
                gpuRenderer = entry.optString("gpu_renderer", "Adreno (TM) 660"),
                gpuVersion = entry.optString("gpu_version", "OpenGL ES 3.2 v1.r38p1"),
                systemSoftware = entry.optString("system_software", "Android OS 13 / API-33 (TP1A.220624.014)"),
                screenWidth = maxOf(sw, sh),
                screenHeight = minOf(sw, sh),
                screenDpi = entry.optString("screen_dpi", "400"),
                memoryMb = entry.optInt("memory", 5602),
                processorDetails = entry.optString("processor_details", "ARM64 FP ASIMD AES | 2840 | 8")
            )
        }.getOrNull()
    }

    suspend fun saveDeviceEntry(uid: String, profile: DeviceProfile): Unit = withContext(Dispatchers.IO) {
        runCatching {
            val raw = provisioner.readWorkspaceFile("devices.json")
            val root = if (!raw.isNullOrBlank()) JSONObject(raw) else JSONObject()
            val entry = JSONObject().apply {
                put("unique_device_id", profile.uniqueDeviceId)
                put("client_ip", profile.clientIp)
                put("brand", profile.brand)
                put("model", profile.model)
                put("gpu_renderer", profile.gpuRenderer)
                put("gpu_version", profile.gpuVersion)
                put("system_software", profile.systemSoftware)
                put("screen_width", profile.screenWidth)
                put("screen_height", profile.screenHeight)
                put("screen_dpi", profile.screenDpi)
                put("memory", profile.memoryMb)
                put("processor_details", profile.processorDetails)
            }
            root.put(uid, entry)
            provisioner.writeWorkspaceFile("devices.json", root.toString(2))
        }
    }

    suspend fun saveDeviceEntry(uid: String, deviceId: String, clientIp: String, model: String) {
        saveDeviceEntry(
            uid = uid,
            profile = pickDiverseDeviceSpec(
                seedKey = uid,
                deviceId = deviceId,
                clientIp = clientIp,
                preferredModel = model
            )
        )
    }

    suspend fun clearExpiredOrCorruptTokenCache(): Int = withContext(Dispatchers.IO) {
        val raw = provisioner.readWorkspaceFile("token_cache.json") ?: return@withContext 0
        runCatching {
            val root = JSONObject(raw)
            val kept = JSONObject()
            var removed = 0
            val nowSec = System.currentTimeMillis() / 1000L
            val keys = root.keys()
            while (keys.hasNext()) {
                val uid = keys.next()
                val entry = root.optJSONObject(uid)
                val jwt = entry?.optString("token", entry.optString("jwt_token", "")).orEmpty()
                val exp = extractJwtExpiryEpoch(jwt)
                val valid = entry != null && jwt.isNotBlank() && (exp == null || exp > nowSec + 60L)
                if (valid) {
                    kept.put(uid, entry)
                } else {
                    removed++
                }
            }
            if (removed > 0) {
                provisioner.writeWorkspaceFile("token_cache.json", kept.toString(2))
            }
            removed
        }.getOrElse {
            provisioner.writeWorkspaceFile("token_cache.json", "{}")
            1
        }
    }

    suspend fun loadJoinedClanUids(): Set<String> = withContext(Dispatchers.IO) {
        parseClanStateJson(provisioner.readWorkspaceFile("clan_state.json").orEmpty())
    }

    suspend fun markClanJoined(vararg uids: String): Set<String> = withContext(Dispatchers.IO) {
        val cleaned = uids.map { it.trim() }.filter { it.isNotEmpty() }
        val existing = parseClanStateJson(provisioner.readWorkspaceFile("clan_state.json").orEmpty()).toMutableSet()
        if (cleaned.isNotEmpty()) {
            existing.addAll(cleaned)
            val arr = JSONArray()
            existing.sorted().forEach { arr.put(it) }
            provisioner.writeWorkspaceFile("clan_state.json", arr.toString(2))
        }
        existing
    }

    companion object {
        private data class HardwarePreset(
            val brand: String,
            val model: String,
            val gpuRenderer: String,
            val gpuVersion: String,
            val systemSoftware: String,
            val screenWidth: Int,
            val screenHeight: Int,
            val screenDpi: String,
            val memoryMb: Int,
            val processorDetails: String
        )

        private val DIVERSE_HARDWARE_PRESETS = listOf(
            HardwarePreset(
                brand = "samsung",
                model = "SM-A155F",
                gpuRenderer = "Mali-G57 MC2",
                gpuVersion = "OpenGL ES 3.2 v1.r38p1",
                systemSoftware = "Android OS 14 / API-34 (UP1A.231005.007/E156BXXS6AYD4)",
                screenWidth = 2340,
                screenHeight = 1080,
                screenDpi = "295",
                memoryMb = 5586,
                processorDetails = "ARM64 FP ASIMD AES | 2200 | 8"
            ),
            HardwarePreset(
                brand = "Samsung",
                model = "SM-G998B",
                gpuRenderer = "Adreno (TM) 660",
                gpuVersion = "OpenGL ES 3.2 V@0615.98",
                systemSoftware = "Android OS 12 / API-31 (SP1A.210812.016)",
                screenWidth = 2400,
                screenHeight = 1080,
                screenDpi = "400",
                memoryMb = 5602,
                processorDetails = "ARM64 FP ASIMD AES | 2840 | 8"
            ),
            HardwarePreset(
                brand = "Xiaomi",
                model = "2201122G",
                gpuRenderer = "Adreno (TM) 730",
                gpuVersion = "OpenGL ES 3.2 V@0615.98",
                systemSoftware = "Android OS 13 / API-33 (TKQ1.220829.002)",
                screenWidth = 2400,
                screenHeight = 1080,
                screenDpi = "400",
                memoryMb = 6144,
                processorDetails = "ARM64 FP ASIMD AES | 3000 | 8"
            ),
            HardwarePreset(
                brand = "Realme",
                model = "RMX3700",
                gpuRenderer = "Mali-G710",
                gpuVersion = "OpenGL ES 3.2 v1.r38p1",
                systemSoftware = "Android OS 14 / API-34 (UP1A.231005.007)",
                screenWidth = 2412,
                screenHeight = 1080,
                screenDpi = "394",
                memoryMb = 5800,
                processorDetails = "ARM64 FP ASIMD AES | 2850 | 8"
            ),
            HardwarePreset(
                brand = "OnePlus",
                model = "CPH2451",
                gpuRenderer = "Adreno (TM) 740",
                gpuVersion = "OpenGL ES 3.2 V@0702.0",
                systemSoftware = "Android OS 13 / API-33 (TP1A.220905.001)",
                screenWidth = 2340,
                screenHeight = 1080,
                screenDpi = "410",
                memoryMb = 6400,
                processorDetails = "ARM64 FP ASIMD AES | 3100 | 8"
            ),
            HardwarePreset(
                brand = "Vivo",
                model = "V2203",
                gpuRenderer = "Mali-G710",
                gpuVersion = "OpenGL ES 3.2 v1.r38p1",
                systemSoftware = "Android OS 12 / API-31 (SP1A.210812.003)",
                screenWidth = 2376,
                screenHeight = 1080,
                screenDpi = "398",
                memoryMb = 5500,
                processorDetails = "ARM64 FP ASIMD AES | 2800 | 8"
            ),
            HardwarePreset(
                brand = "Poco",
                model = "M2102J20SG",
                gpuRenderer = "Adreno (TM) 660",
                gpuVersion = "OpenGL ES 3.2 V@0615.98",
                systemSoftware = "Android OS 13 / API-33 (TKQ1.221013.002)",
                screenWidth = 2400,
                screenHeight = 1080,
                screenDpi = "395",
                memoryMb = 5602,
                processorDetails = "ARM64 FP ASIMD AES | 2960 | 8"
            ),
            HardwarePreset(
                brand = "HONOR",
                model = "LGN-LX2",
                gpuRenderer = "Adreno (TM) 610",
                gpuVersion = "OpenGL ES 3.2 V@0615.98 (GIT@0c393b63cf, I94e2bd5684, 1746191168) (Date:05/02/25)",
                systemSoftware = "Android OS 15 / API-35 (HONORLGN-L42/9.0.0.226C636E10R2P2)",
                screenWidth = 1610,
                screenHeight = 720,
                screenDpi = "272",
                memoryMb = 7659,
                processorDetails = "ARM64 FP ASIMD AES | 5606 | 8"
            )
        )

        fun pickDiverseDeviceSpec(
            seedKey: String,
            deviceId: String,
            clientIp: String,
            preferredModel: String? = null
        ): DeviceProfile {
            val cleanedPref = preferredModel?.trim().orEmpty()
            val preset = if (cleanedPref.isNotEmpty()) {
                DIVERSE_HARDWARE_PRESETS.firstOrNull {
                    cleanedPref.contains(it.model, ignoreCase = true)
                }
            } else {
                null
            } ?: DIVERSE_HARDWARE_PRESETS[kotlin.math.abs(seedKey.hashCode()) % DIVERSE_HARDWARE_PRESETS.size]

            return DeviceProfile(
                uniqueDeviceId = deviceId,
                clientIp = clientIp,
                brand = preset.brand,
                model = preset.model,
                gpuRenderer = preset.gpuRenderer,
                gpuVersion = preset.gpuVersion,
                systemSoftware = preset.systemSoftware,
                screenWidth = preset.screenWidth,
                screenHeight = preset.screenHeight,
                screenDpi = preset.screenDpi,
                memoryMb = preset.memoryMb,
                processorDetails = preset.processorDetails
            )
        }

        private fun extractJwtExpiryEpoch(jwt: String): Long? {
            if (jwt.isBlank()) return null
            return runCatching {
                val part = jwt.split(".").getOrNull(1) ?: return@runCatching null
                val padded = part + "=".repeat((4 - (part.length % 4)) % 4)
                val decoded = java.util.Base64.getUrlDecoder().decode(padded)
                val obj = JSONObject(String(decoded, java.nio.charset.StandardCharsets.UTF_8))
                obj.optLong("exp", 0L).takeIf { it > 0L }
            }.getOrNull()
        }

        fun parseClanStateJson(raw: String): Set<String> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return emptySet()
            return runCatching {
                val parsed = JsonParser.parseString(trimmed)
                when {
                    parsed.isJsonArray -> buildSet {
                        parsed.asJsonArray.forEach { elem ->
                            if (elem.isJsonPrimitive) {
                                val v = elem.asString.trim()
                                if (v.isNotEmpty()) add(v)
                            }
                        }
                    }
                    parsed.isJsonObject -> {
                        val obj = parsed.asJsonObject
                        val uidsArr = (obj.get("joined_uids") ?: obj.get("uids"))?.takeIf { it.isJsonArray }?.asJsonArray
                        buildSet {
                            if (uidsArr != null) {
                                uidsArr.forEach { elem ->
                                    if (elem.isJsonPrimitive) {
                                        val v = elem.asString.trim()
                                        if (v.isNotEmpty()) add(v)
                                    }
                                }
                            } else {
                                obj.entrySet().forEach { (k, v) ->
                                    val key = k.trim()
                                    val enabled = v.isJsonPrimitive && (!v.asJsonPrimitive.isBoolean || v.asBoolean)
                                    if (key.isNotEmpty() && enabled) add(key)
                                }
                            }
                        }
                    }
                    else -> emptySet()
                }
            }.getOrDefault(emptySet())
        }
    }

    suspend fun loadGlorySnapshot(): GlorySnapshot = withContext(Dispatchers.IO) {
        val gloryJson = provisioner.readWorkspaceFile("glory.json")
            ?: return@withContext GlorySnapshot(718L, "Synced")
        runCatching {
            val obj = JSONObject(gloryJson)
            GlorySnapshot(
                totalGlory = obj.optLong("glory", 718L),
                updatedAt = obj.optString("updated_at", "Synced")
            )
        }.getOrDefault(GlorySnapshot(718L, "Synced"))
    }

    suspend fun incrementGlory(delta: Long, timestamp: String): GlorySnapshot = withContext(Dispatchers.IO) {
        val current = loadGlorySnapshot()
        val updated = GlorySnapshot(current.totalGlory + delta, timestamp)
        runCatching {
            val obj = JSONObject().apply {
                put("glory", updated.totalGlory)
                put("updated_at", timestamp)
            }
            provisioner.writeWorkspaceFile("glory.json", obj.toString(2))
        }
        updated
    }

    suspend fun loadClanHistory(): List<ClanGlorySummary> = withContext(Dispatchers.IO) {
        val clanJson = provisioner.readWorkspaceFile("clan_history.json")
            ?: return@withContext emptyList()
        runCatching {
            val root = JSONObject(clanJson)
            buildList {
                val keys = root.keys()
                while (keys.hasNext()) {
                    val clanId = keys.next()
                    val obj = root.optJSONObject(clanId) ?: continue
                    val historyArr = obj.optJSONArray("history") ?: JSONArray()
                    var latestTotal = obj.optLong("initial_total_glory", 0L)
                    var latestWeekly = obj.optLong("initial_weekly_glory", 0L)
                    var weeklyGained = 0L
                    var totalGained = 0L
                    var lastTime = "--:--"
                    for (i in 0 until historyArr.length()) {
                        val item = historyArr.optJSONObject(i) ?: continue
                        val t = item.optLong("total_glory", 0L)
                        if (t > 0L) latestTotal = t
                        latestWeekly = item.optLong("weekly_glory", latestWeekly)
                        weeklyGained = item.optLong("weekly_gained", weeklyGained)
                        totalGained = item.optLong("total_gained", totalGained)
                        lastTime = item.optString("time", lastTime)
                    }
                    add(
                        ClanGlorySummary(
                            clanId = clanId,
                            initialTotalGlory = obj.optLong("initial_total_glory", 0L),
                            latestTotalGlory = latestTotal,
                            weeklyGlory = latestWeekly,
                            weeklyGained = weeklyGained,
                            totalGained = totalGained,
                            lastUpdatedTime = lastTime,
                            entryCount = historyArr.length()
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
