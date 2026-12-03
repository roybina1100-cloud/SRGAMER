package com.example.engine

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

    suspend fun saveDeviceEntry(uid: String, deviceId: String, clientIp: String, model: String): Unit = withContext(Dispatchers.IO) {
        runCatching {
            val raw = provisioner.readWorkspaceFile("devices.json")
            val root = if (!raw.isNullOrBlank()) JSONObject(raw) else JSONObject()
            val brand = model.substringBefore(" ").ifBlank { "Xiaomi" }
            val entry = JSONObject().apply {
                put("unique_device_id", deviceId)
                put("client_ip", clientIp)
                put("brand", brand)
                put("model", model)
                put("gpu_renderer", "Adreno (TM) 618")
                put("system_software", "Android OS 13 / API-33 (TP1A.220624.014)")
            }
            root.put(uid, entry)
            provisioner.writeWorkspaceFile("devices.json", root.toString(2))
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
