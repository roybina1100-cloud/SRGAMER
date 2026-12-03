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

class WorkspaceDataRepository(private val provisioner: WorkspaceProvisioner) {

    suspend fun loadAccounts(): List<BotAccount> = withContext(Dispatchers.IO) {
        val accJson = provisioner.readWorkspaceFile("accounts.json") ?: return@withContext emptyList()
        val cacheMap = loadTokenAddressMap()

        runCatching {
            val arr = JSONArray(accJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val uid = obj.optString("uid").trim()
                    val password = obj.optString("password").trim()
                    if (uid.isEmpty() || password.isEmpty()) continue
                    add(
                        BotAccount(
                            uid = uid,
                            password = password,
                            accountId = obj.optString("account_id", uid),
                            name = obj.optString("name", "SR_$uid"),
                            region = obj.optString("region", "IND").uppercase(),
                            server = obj.optString("server", "INDIA"),
                            level = obj.optInt("level", 1),
                            ip = obj.optString("ip", "106.200.167.136"),
                            deviceId = obj.optString("device_id", ""),
                            jwtToken = obj.optString("jwt_token", ""),
                            clanId = obj.optString("clan_id", "3057112074"),
                            functionalAddr = cacheMap[uid] ?: "202.181.79.69:39699"
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun loadTokenAddressMap(): Map<String, String> {
        val tokenJson = provisioner.readWorkspaceFile("token_cache.json") ?: return emptyMap()
        return runCatching {
            val root = JSONObject(tokenJson)
            buildMap {
                val keys = root.keys()
                while (keys.hasNext()) {
                    val uid = keys.next()
                    val entry = root.optJSONObject(uid) ?: continue
                    val addr = entry.optString("functional_addrs", "")
                    if (addr.isNotBlank()) put(uid, addr)
                }
            }
        }.getOrDefault(emptyMap())
    }

    suspend fun appendNewAccount(account: BotAccount): Unit = withContext(Dispatchers.IO) {
        runCatching {
            val existing = provisioner.readWorkspaceFile("accounts.json")
            val arr = if (!existing.isNullOrBlank()) JSONArray(existing) else JSONArray()
            for (i in 0 until arr.length()) {
                if (arr.optJSONObject(i)?.optString("uid") == account.uid) return@runCatching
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
            }
            arr.put(obj)
            provisioner.writeWorkspaceFile("accounts.json", arr.toString(2))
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
