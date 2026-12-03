package com.example.engine

import com.example.data.local.SandboxConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.Proxy

data class VaultRuntimeOverrides(
    val releaseVersion: String = "OB55",
    val gameVersion: String = "1.132.21",
    val gameVersionCode: String = "2019121229",
    val unityVersion: String = "2018.4.12f1",
    val urlGuestRegister: String = "https://100067.connect.garena.com/api/v2/oauth/guest:register",
    val urlTokenGrant: String = "https://100067.connect.garena.com/api/v2/oauth/guest/token:grant",
    val urlTokenGrantLegacy: String = "https://100067.connect.garena.com/oauth/guest/token/grant",
    val urlMajorLogin: String = "https://loginbp.ppmainecoonghj.com/MajorLogin",
    val urlMajorRegister: String = "https://loginbp.ppmainecoonghj.com/MajorRegister",
    val urlGetLoginData: String = "https://clientbp.ppmainecoonghj.com/GetLoginData",
    val urlJoinClan: String = "https://clientbp.ppmainecoonghj.com/RequestJoinClan",
    val defaultBio: String = "TELEGRAM @srgamerpro join for guild Glory",
    val clanIdOverride: String = "",
    val nickPrefix: String = "SR",
    val defaultRegionOverride: String = "",
    val defaultBotCountOverride: Int = 0,
    val brModeId: Int = 1,
    val brMapId: Int = 1,
    val startMatchIntervalMs: Long = 3000L,
    val customProxies: List<String> = emptyList(),
    val extraScriptUrls: List<String> = emptyList(),
    val activeModules: List<String> = emptyList()
)

/**
 * Parses and runs Admin-uploaded or bundled Python/config vault modules strictly in memory.
 * Never writes decrypted module source onto disk or external storage.
 */
object VaultScriptRuntime {

    private val stringAssignRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]{0,40})\s*=\s*["']([^"']+)["']""")
    private val intAssignRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]{0,40})\s*=\s*(\d+(?:\.\d+)?)""")
    private val printRegex = Regex("""^\s*print\((.+)\)\s*$""")
    private val urlRegex = Regex("""https?://[^\s"'`<>)}\]]+""")
    private val proxyEndpointRegex = Regex("""(?<!\d)(\d{1,3}(?:\.\d{1,3}){3}:\d{2,5})(?!\d)""")

    fun parseOverridesFromSources(sources: Map<String, String>): VaultRuntimeOverrides {
        var releaseVersion = "OB55"
        var gameVersion = "1.132.21"
        var gameVersionCode = "2019121229"
        var unityVersion = "2018.4.12f1"
        var urlGuestRegister = "https://100067.connect.garena.com/api/v2/oauth/guest:register"
        var urlTokenGrant = "https://100067.connect.garena.com/api/v2/oauth/guest/token:grant"
        var urlTokenGrantLegacy = "https://100067.connect.garena.com/oauth/guest/token/grant"
        var urlMajorLogin = "https://loginbp.ppmainecoonghj.com/MajorLogin"
        var urlMajorRegister = "https://loginbp.ppmainecoonghj.com/MajorRegister"
        var urlGetLoginData = "https://clientbp.ppmainecoonghj.com/GetLoginData"
        var urlJoinClan = "https://clientbp.ppmainecoonghj.com/RequestJoinClan"
        var defaultBio = "TELEGRAM @srgamerpro join for guild Glory"
        var clanIdOverride = ""
        var nickPrefix = "SR"
        var defaultRegionOverride = ""
        var defaultBotCountOverride = 0
        var brModeId = 1
        var brMapId = 1
        var startMatchIntervalMs = 3000L
        val customProxies = linkedSetOf<String>()
        val extraUrls = linkedSetOf<String>()

        for ((name, content) in sources) {
            if (!name.endsWith(".py", true) && !name.endsWith(".cfg", true) &&
                !name.endsWith(".ini", true) && !name.endsWith(".txt", true)
            ) {
                continue
            }

            content.lineSequence().forEach { line ->
                val clean = line.substringBefore("#").trim()
                if (clean.isEmpty()) return@forEach

                val strMatch = stringAssignRegex.find(clean)
                if (strMatch != null) {
                    val key = strMatch.groupValues[1].uppercase()
                    val value = strMatch.groupValues[2].trim()
                    when (key) {
                        "RELEASE_VERSION", "RELEASE_VER", "GEN_RELEASEVER" -> releaseVersion = value
                        "GAME_VERSION", "GEN_GAMEVER" -> gameVersion = value
                        "GAME_VERSION_CODE" -> gameVersionCode = value
                        "UNITY_VERSION", "GEN_UVER" -> unityVersion = value
                        "URL_GUEST_REGISTER" -> if (value.startsWith("http")) urlGuestRegister = value
                        "URL_TOKEN_GRANT" -> if (value.startsWith("http")) urlTokenGrant = value
                        "URL_TOKEN_GRANT_LEGACY" -> if (value.startsWith("http")) urlTokenGrantLegacy = value
                        "URL_MAJOR_LOGIN" -> if (value.startsWith("http")) urlMajorLogin = value
                        "URL_MAJOR_REGISTER" -> if (value.startsWith("http")) urlMajorRegister = value
                        "URL_GETLOGIN_IND", "URL_GET_LOGIN_DATA" -> if (value.startsWith("http")) urlGetLoginData = value
                        "URL_JOIN_CLAN" -> if (value.startsWith("http")) urlJoinClan = value
                        "DEFAULT_BIO", "BIO" -> defaultBio = value
                        "CLAN_ID", "GUILD_ID", "AUTO_JOIN_CLAN_ID" -> {
                            if (value.all { it.isDigit() } && value.isNotEmpty()) clanIdOverride = value
                        }
                        "PREFIX", "NICK_PREFIX", "GEN_NAME_PREFIX" -> {
                            nickPrefix = value.trimEnd('_').ifBlank { "SR" }
                        }
                        "REGION", "SERVER_REGION", "DEFAULT_REGION" -> {
                            val norm = when (value.uppercase()) {
                                "IN", "IND" -> "IND"
                                "BD", "SG", "ID", "BR", "TH", "VN", "TW" -> value.uppercase()
                                else -> ""
                            }
                            if (norm.isNotEmpty()) defaultRegionOverride = norm
                        }
                        "PROXY", "PROXY_URL", "CUSTOM_PROXY" -> customProxies += value
                    }
                }

                val numMatch = intAssignRegex.find(clean)
                if (numMatch != null) {
                    val key = numMatch.groupValues[1].uppercase()
                    val rawNum = numMatch.groupValues[2]
                    when (key) {
                        "CLAN_ID", "GUILD_ID", "AUTO_JOIN_CLAN_ID" -> {
                            val digits = rawNum.substringBefore(".")
                            if (digits.length >= 4) clanIdOverride = digits
                        }
                        "COUNT", "BOT_COUNT", "NUM_ACCOUNTS", "ACCOUNT_COUNT", "BATCH_SIZE" -> {
                            val parsed = rawNum.toDoubleOrNull()?.toInt()
                            if (parsed != null && parsed in 1..25) {
                                defaultBotCountOverride = parsed
                            }
                        }
                        "BR_MODE_ID" -> brModeId = rawNum.toDoubleOrNull()?.toInt()?.coerceAtLeast(1) ?: brModeId
                        "BR_MAP_ID" -> brMapId = rawNum.toDoubleOrNull()?.toInt()?.coerceAtLeast(1) ?: brMapId
                        "START_MATCH_INTERVAL" -> {
                            val sec = rawNum.toDoubleOrNull() ?: 3.0
                            startMatchIntervalMs = (sec * 1000.0).toLong().coerceIn(800L, 15000L)
                        }
                    }
                }

                val isProxyLine = clean.contains("PROXY", ignoreCase = true) ||
                    name.contains("proxy", ignoreCase = true) ||
                    (name.endsWith(".txt", true) && clean.matches(Regex("""^((?:https?|socks[45]?)://)?[^\s:]+:\d{2,5}$""")))
                if (isProxyLine) {
                    proxyEndpointRegex.findAll(clean).forEach { m ->
                        customProxies += m.groupValues[1]
                    }
                }

                if (name !in BUNDLED_SYSTEM_SCRIPTS) {
                    urlRegex.findAll(clean).forEach { m ->
                        val url = m.value.trimEnd(',', ';', '.', '"', '\'')
                        if (url.startsWith("http")) extraUrls += url
                    }
                }
            }
        }

        return VaultRuntimeOverrides(
            releaseVersion = releaseVersion,
            gameVersion = gameVersion,
            gameVersionCode = gameVersionCode,
            unityVersion = unityVersion,
            urlGuestRegister = urlGuestRegister,
            urlTokenGrant = urlTokenGrant,
            urlTokenGrantLegacy = urlTokenGrantLegacy,
            urlMajorLogin = urlMajorLogin,
            urlMajorRegister = urlMajorRegister,
            urlGetLoginData = urlGetLoginData,
            urlJoinClan = urlJoinClan,
            defaultBio = defaultBio,
            clanIdOverride = clanIdOverride,
            nickPrefix = nickPrefix,
            defaultRegionOverride = defaultRegionOverride,
            defaultBotCountOverride = defaultBotCountOverride,
            brModeId = brModeId,
            brMapId = brMapId,
            startMatchIntervalMs = startMatchIntervalMs,
            customProxies = customProxies.toList(),
            extraScriptUrls = extraUrls.toList(),
            activeModules = sources.keys.sorted()
        )
    }

    fun parseVaultOverrides(provisioner: WorkspaceProvisioner): VaultRuntimeOverrides {
        val loaded = linkedMapOf<String, String>()
        val manifestModules = runCatching {
            val all = provisioner.expectedAssetFiles
            val extraNames = provisioner.listAllKnownNamesSync()
            (all + extraNames).distinct()
        }.getOrDefault(provisioner.expectedAssetFiles)

        for (fileName in manifestModules) {
            if (fileName.endsWith(".py", true) || fileName.endsWith(".cfg", true) ||
                fileName.endsWith(".ini", true) || fileName.endsWith(".txt", true)
            ) {
                provisioner.readWorkspaceFile(fileName)?.let { content ->
                    loaded[fileName] = content
                }
            }
        }
        return parseOverridesFromSources(loaded)
    }

    fun executeVaultModulePreview(
        provisioner: WorkspaceProvisioner,
        fileName: String,
        onLog: (String, LogSeverity) -> Unit
    ) {
        val cleanName = fileName.trim()
        val content = provisioner.readWorkspaceFile(cleanName)
        if (content == null) {
            onLog("⚠️ Vault script '$cleanName' not found; executing primary engine.", LogSeverity.WARNING)
            return
        }
        val lines = content.lines().size
        onLog("🐍 Executing encrypted module '$cleanName' ($lines lines) in isolated runtime...", LogSeverity.ACCENT)
        val overrides = parseOverridesFromSources(mapOf(cleanName to content))
        onLog(
            "⚙ [$cleanName] VER=${overrides.releaseVersion} (${overrides.gameVersion}) • PREFIX=${overrides.nickPrefix} • BIO=OK",
            LogSeverity.INFO
        )
    }

    suspend fun executeVaultModule(
        provisioner: WorkspaceProvisioner,
        fileName: String,
        proxyManager: ProxyManager,
        httpClient: OkHttpClient,
        garenaEngine: GarenaAccountEngine? = null,
        config: SandboxConfig = SandboxConfig(),
        onLog: (String, LogSeverity) -> Unit,
        onProxyStatus: ((String) -> Unit)? = null
    ): Boolean {
        val cleanName = fileName.trim()
        val content = provisioner.readWorkspaceFile(cleanName) ?: return false

        onLog("▶ Running encrypted vault file '$cleanName' (${content.length} chars)...", LogSeverity.ACCENT)

        if (cleanName.endsWith(".json", ignoreCase = true)) {
            return runJsonModule(cleanName, content, onLog)
        }

        val fileOverrides = parseOverridesFromSources(mapOf(cleanName to content))
        val vaultOverrides = parseVaultOverrides(provisioner)

        val vars = linkedMapOf<String, String>()
        val urls = linkedSetOf<String>()
        val endpoints = linkedSetOf<String>()
        var printedCount = 0

        content.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach

            stringAssignRegex.find(line)?.let { m ->
                vars[m.groupValues[1]] = m.groupValues[2]
            }
            intAssignRegex.find(line)?.let { m ->
                vars[m.groupValues[1]] = m.groupValues[2]
            }
            urlRegex.findAll(line).forEach { m ->
                val foundUrl = m.value.trimEnd(',', ';', '.', '"', '\'')
                if (!foundUrl.contains("example.com", ignoreCase = true)) {
                    urls += foundUrl
                }
            }
            proxyEndpointRegex.findAll(line).forEach { m ->
                endpoints += m.groupValues[1]
            }

            if (printedCount < 8) {
                printRegex.find(line)?.let { pm ->
                    val arg = pm.groupValues[1].trim()
                    val literal = arg.removeSurrounding("\"").removeSurrounding("'")
                    val rendered = if (literal != arg && !literal.startsWith("f\"") && !literal.startsWith("f'")) {
                        literal
                    } else if (vars.containsKey(arg)) {
                        vars[arg] ?: arg
                    } else {
                        var expanded = arg.removePrefix("f\"").removePrefix("f'").removeSuffix("\"").removeSuffix("'")
                        vars.forEach { (k, v) ->
                            expanded = expanded.replace("{$k}", v)
                        }
                        expanded
                    }
                    if (rendered.isNotBlank()) {
                        onLog("  [py] $rendered", LogSeverity.INFO)
                        printedCount++
                    }
                }
            }
        }

        if (vars.isNotEmpty()) {
            val summary = vars.entries.take(5).joinToString(" | ") { "${it.key}=${it.value}" }
            onLog("⚙ Parsed ${vars.size} config symbol(s): $summary", LogSeverity.SUCCESS)
        }

        // If this is guest_generator.py or any Admin-uploaded guest generator script, run live generation!
        val isGuestGeneratorScript = cleanName.equals("guest_generator.py", ignoreCase = true) ||
            (cleanName.endsWith(".py", ignoreCase = true) && (
                content.contains("guest:register") ||
                    content.contains("AccountGenerator") ||
                    content.contains("generate_batch") ||
                    content.contains("MajorRegister")
                ))

        if (isGuestGeneratorScript && garenaEngine != null) {
            val targetRegion = fileOverrides.defaultRegionOverride.ifBlank { config.region.ifBlank { "BD" } }
            val targetCount = if (fileOverrides.defaultBotCountOverride > 0) {
                fileOverrides.defaultBotCountOverride
            } else {
                config.botCount.coerceIn(1, 8)
            }
            val targetGuild = fileOverrides.clanIdOverride.ifBlank { config.guildId }
            val mergedOverrides = vaultOverrides.copy(
                releaseVersion = if (fileOverrides.releaseVersion != "OB55") fileOverrides.releaseVersion else vaultOverrides.releaseVersion,
                gameVersion = if (fileOverrides.gameVersion != "1.132.21") fileOverrides.gameVersion else vaultOverrides.gameVersion,
                nickPrefix = if (fileOverrides.nickPrefix != "SR") fileOverrides.nickPrefix else vaultOverrides.nickPrefix,
                clanIdOverride = fileOverrides.clanIdOverride.ifBlank { vaultOverrides.clanIdOverride },
                defaultBio = if (fileOverrides.defaultBio != "TELEGRAM @srgamerpro join for guild Glory") fileOverrides.defaultBio else vaultOverrides.defaultBio,
                customProxies = (fileOverrides.customProxies + vaultOverrides.customProxies).distinct()
            )
            val created = garenaEngine.generateStandaloneBatch(
                region = targetRegion,
                requestedCount = targetCount,
                guildId = targetGuild,
                proxyMode = config.proxyMode,
                customProxy = config.customProxy,
                overrides = mergedOverrides,
                onLog = onLog,
                onProxyStatus = { label -> onProxyStatus?.invoke(label) }
            )
            onLog(
                "✔ Finished '$cleanName' (${created.size}/$targetCount live accounts saved to encrypted vault)",
                if (created.isNotEmpty()) LogSeverity.SUCCESS else LogSeverity.WARNING
            )
            return true
        }

        var reachableCount = 0
        if (endpoints.isNotEmpty()) {
            val rawList = (fileOverrides.customProxies + endpoints).distinct().take(8)
            onLog("🛰️ Verifying ${rawList.size} HTTPS CONNECT proxy endpoint(s)...", LogSeverity.INFO)
            val verifiedProxies = proxyManager.probeEndpoints(rawList)
            verifiedProxies.forEach { node ->
                reachableCount++
                onLog("✔ [$cleanName] HTTPS Tunnel READY: ${node.host}:${node.port} (${node.latencyMs}ms)", LogSeverity.SUCCESS)
            }
            if (verifiedProxies.isEmpty()) {
                onLog("⚠️ [$cleanName] Listed proxy endpoint(s) blocked HTTPS CONNECT — auto failover will use direct/live pool", LogSeverity.WARNING)
            }
        }

        val directClient by lazy { proxyManager.buildDirectHttpClient() }
        urls.take(4).forEach { url ->
            val t0 = System.currentTimeMillis()
            var status = runCatching {
                val req = Request.Builder().url(url).get().build()
                httpClient.newCall(req).execute().use { resp -> resp.code }
            }.getOrDefault(-1)

            if (status !in 200..499 && httpClient.proxy != Proxy.NO_PROXY) {
                status = runCatching {
                    val req = Request.Builder().url(url).get().build()
                    directClient.newCall(req).execute().use { resp -> resp.code }
                }.getOrDefault(-1)
            }

            val ms = System.currentTimeMillis() - t0
            if (status in 200..499) {
                reachableCount++
                onLog("🌐 [$cleanName] GET $url -> HTTP $status (${ms}ms)", LogSeverity.SUCCESS)
            } else {
                onLog("⚠️ [$cleanName] Endpoint check unreachable: $url", LogSeverity.WARNING)
            }
        }

        onLog(
            "✔ Finished '$cleanName' (Symbols: ${vars.size}, Live endpoints verified: $reachableCount)",
            LogSeverity.SUCCESS
        )
        return true
    }

    private fun runJsonModule(
        fileName: String,
        content: String,
        onLog: (String, LogSeverity) -> Unit
    ): Boolean {
        val trimmed = content.trim()
        return runCatching {
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                onLog("✔ [$fileName] Valid JSON Array (${arr.length()} record(s))", LogSeverity.SUCCESS)
                val preview = (0 until minOf(3, arr.length())).mapNotNull { idx ->
                    val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val uid = o.optString("uid")
                    val name = o.optString("name", o.optString("nickname", ""))
                    if (uid.isNotBlank()) "$name($uid)" else null
                }
                if (preview.isNotEmpty()) {
                    onLog("  Sample: ${preview.joinToString(", ")}", LogSeverity.INFO)
                }
            } else {
                val obj = JSONObject(trimmed)
                onLog("✔ [$fileName] Valid JSON Object (${obj.length()} key(s))", LogSeverity.SUCCESS)
            }
            true
        }.getOrElse { err ->
            onLog("✖ [$fileName] Invalid JSON: ${err.localizedMessage ?: "Parse error"}", LogSeverity.ERROR)
            true
        }
    }

    private val BUNDLED_SYSTEM_SCRIPTS = setOf(
        "main.py", "br_engine.py", "guest_generator.py", "auto_deps.py",
        "homor_rudp.py", "message_ids.py", "data_pb2.py", "infoClan_pb2.py",
        "reqClan_pb2.py", "StartMatch_pb2.py", "thunderFF_pb2.py", "requirements.txt"
    )
}
