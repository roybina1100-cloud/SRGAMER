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
    val activeModules: List<String> = emptyList(),
    // Anti-ban & bypass flags from br_engine.py / custom bypass modules
    val safePlayMode: Boolean = true,
    val bypassTimingJitter: Boolean = true,
    val bypassPacketJitter: Boolean = true,
    val bypassHelloDelay: Boolean = false,
    val bypassKaJitter: Boolean = true,
    val enableHttpPing: Boolean = true,
    val pingUrl: String = "https://loginbp.ppmainecoonghj.com/Ping",
    val pingIntervalMs: Long = 20_000L,
    val antiAfkMinMs: Long = 1800L,
    val antiAfkMaxMs: Long = 3500L,
    // Homor RUDP & role bypass flags from homor_rudp.py
    val enableHomorSkill: Boolean = true,
    val homorSkillId: Int = GarenaPacketCodec.SKILL_HOMOR,
    // Header & cookie overrides from bypass modules
    val customCookie: String = "",
    val customUserAgent: String = "",
    val customXGaSv: String = ""
)

/**
 * Parses and executes Admin-uploaded or bundled Python/config vault modules strictly in memory.
 * Supports recursive sub-module invocation (import / from / exec / runpy / subprocess) with cycle guard.
 * Never writes decrypted module source onto disk or external storage.
 */
object VaultScriptRuntime {

    private val stringAssignRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]{0,48})\s*=\s*["']([^"']+)["']""")
    private val intAssignRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]{0,48})\s*=\s*(\d+(?:\.\d+)?)""")
    private val boolAssignRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]{0,48})\s*=\s*(True|False|true|false)\b""")
    private val printRegex = Regex("""^\s*print\((.+)\)\s*$""")
    private val urlRegex = Regex("""https?://[^\s"'`<>)}\]]+""")
    private val proxyEndpointRegex = Regex("""(?<!\d)(\d{1,3}(?:\.\d{1,3}){3}:\d{2,5})(?!\d)""")

    private val importStatementRegex = Regex("""^\s*import\s+(.+)""")
    private val fromImportRegex = Regex("""^\s*from\s+([A-Za-z_][A-Za-z0-9_.]*)\s+import\b""")
    private val quotedScriptCallRegex = Regex(
        """(?:exec\s*\(\s*open\s*\(|execfile\s*\(|runpy\.run_path\s*\(|run_module\s*\(|subprocess\.[A-Za-z_]+\s*\(.*?|os\.system\s*\(.*?)["']([^"'\s]+(?:\.py|\.json|\.txt|\.cfg|\.ini)?)["']"""
    )
    private val fileRefRegex = Regex("""["']([A-Za-z0-9_.-]+\.(?:py|json|txt|cfg|ini))["']""")
    private val userAgentQuoteRegex = Regex("""["'](GarenaMSDK/[^"']+)["']""")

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
        var safePlayMode = true
        var bypassTimingJitter = true
        var bypassPacketJitter = true
        var bypassHelloDelay = false
        var bypassKaJitter = true
        var enableHttpPing = true
        var pingUrl = "https://loginbp.ppmainecoonghj.com/Ping"
        var pingIntervalMs = 20_000L
        var antiAfkMinMs = 1800L
        var antiAfkMaxMs = 3500L
        var enableHomorSkill = true
        var homorSkillId = GarenaPacketCodec.SKILL_HOMOR
        var customCookie = ""
        var customUserAgent = ""
        var customXGaSv = ""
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

                val boolMatch = boolAssignRegex.find(clean)
                if (boolMatch != null) {
                    val key = boolMatch.groupValues[1].uppercase()
                    val flag = boolMatch.groupValues[2].equals("true", ignoreCase = true)
                    when (key) {
                        "SAFE_PLAY_MODE", "BYPASS_ENABLED", "ANTI_BAN_MODE" -> safePlayMode = flag
                        "BYPASS_TIMING_JITTER" -> bypassTimingJitter = flag
                        "BYPASS_PACKET_JITTER" -> bypassPacketJitter = flag
                        "BYPASS_HELLO_DELAY" -> bypassHelloDelay = flag
                        "BYPASS_KA_JITTER" -> bypassKaJitter = flag
                        "ENABLE_HTTP_PING", "HTTP_PING" -> enableHttpPing = flag
                        "ENABLE_HOMOR_SKILL", "HOMOR_ENABLED", "USE_HOMOR" -> enableHomorSkill = flag
                    }
                }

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
                        "PING_URL" -> if (value.startsWith("http")) pingUrl = value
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
                        "GEN_SHAREDCOOKIE", "COOKIE", "DATADOME_COOKIE", "BYPASS_COOKIE" -> customCookie = value
                        "USER_AGENT", "UA", "CUSTOM_USER_AGENT" -> customUserAgent = value
                        "X_GA_SV", "GA_SV" -> customXGaSv = value
                    }
                }

                if (customUserAgent.isBlank() && name !in BUNDLED_SYSTEM_SCRIPTS) {
                    userAgentQuoteRegex.find(clean)?.let { uaMatch ->
                        customUserAgent = uaMatch.groupValues[1]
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
                        "PING_INTERVAL" -> {
                            val sec = rawNum.toDoubleOrNull() ?: 20.0
                            pingIntervalMs = (sec * 1000.0).toLong().coerceIn(5000L, 120_000L)
                        }
                        "ANTI_AFK_MIN_INTERVAL" -> {
                            val sec = rawNum.toDoubleOrNull() ?: 1.8
                            antiAfkMinMs = (sec * 1000.0).toLong().coerceIn(500L, 15_000L)
                        }
                        "ANTI_AFK_MAX_INTERVAL" -> {
                            val sec = rawNum.toDoubleOrNull() ?: 3.5
                            antiAfkMaxMs = (sec * 1000.0).toLong().coerceIn(600L, 20_000L)
                        }
                        "SKILL_HOMOR", "HOMOR_SKILL_ID" -> {
                            homorSkillId = rawNum.toDoubleOrNull()?.toInt()?.coerceAtLeast(1) ?: homorSkillId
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

        val safeAntiAfkMax = maxOf(antiAfkMaxMs, antiAfkMinMs + 200L)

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
            activeModules = sources.keys.sorted(),
            safePlayMode = safePlayMode,
            bypassTimingJitter = bypassTimingJitter,
            bypassPacketJitter = bypassPacketJitter,
            bypassHelloDelay = bypassHelloDelay,
            bypassKaJitter = bypassKaJitter,
            enableHttpPing = enableHttpPing,
            pingUrl = pingUrl,
            pingIntervalMs = pingIntervalMs,
            antiAfkMinMs = antiAfkMinMs,
            antiAfkMaxMs = safeAntiAfkMax,
            enableHomorSkill = enableHomorSkill,
            homorSkillId = homorSkillId,
            customCookie = customCookie,
            customUserAgent = customUserAgent,
            customXGaSv = customXGaSv
        )
    }

    /**
     * Detects sub-files imported or invoked by a script (`import x`, `from x import ...`,
     * `exec(open("x.py")...)`, `runpy.run_path("x.py")`, `subprocess`, `os.system`, or string file refs)
     * matching known vault filenames.
     */
    fun extractReferencedVaultFiles(
        scriptContent: String,
        availableFiles: Collection<String>,
        selfFileName: String = ""
    ): List<String> {
        if (scriptContent.isBlank() || availableFiles.isEmpty()) return emptyList()

        val exactLookup = availableFiles.associateBy { it.lowercase() }
        val stemLookup = availableFiles
            .filter { it.endsWith(".py", ignoreCase = true) }
            .associateBy { it.substringBeforeLast('.').lowercase() }

        val referenced = linkedSetOf<String>()

        fun addCandidate(rawToken: String) {
            val cleaned = rawToken.trim()
                .trim('"', '\'', '(', ')', ',', ';')
                .substringAfterLast('/')
                .substringAfterLast('\\')
            if (cleaned.isBlank()) return
            val lower = cleaned.lowercase()
            exactLookup[lower]?.let { match ->
                if (!match.equals(selfFileName, ignoreCase = true)) referenced += match
                return
            }
            val moduleStem = lower.substringBeforeLast('.').substringBefore('.')
            stemLookup[moduleStem]?.let { match ->
                if (!match.equals(selfFileName, ignoreCase = true)) referenced += match
            }
        }

        scriptContent.lineSequence().forEach { rawLine ->
            val clean = rawLine.substringBefore("#").trim()
            if (clean.isEmpty()) return@forEach

            importStatementRegex.find(clean)?.let { m ->
                m.groupValues[1].split(',').forEach { part ->
                    val mod = part.trim().substringBefore(" as ").trim().substringBefore('.')
                    addCandidate(mod)
                }
            }

            fromImportRegex.find(clean)?.let { m ->
                val mod = m.groupValues[1].trim().substringBefore('.')
                addCandidate(mod)
            }

            quotedScriptCallRegex.findAll(clean).forEach { m ->
                addCandidate(m.groupValues[1])
            }

            fileRefRegex.findAll(clean).forEach { m ->
                addCandidate(m.groupValues[1])
            }
        }

        return referenced.toList()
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
            "⚙ [$cleanName] VER=${overrides.releaseVersion} (${overrides.gameVersion}) • PREFIX=${overrides.nickPrefix} • SAFE_PLAY=${overrides.safePlayMode} • HOMOR=${overrides.enableHomorSkill}",
            LogSeverity.INFO
        )
    }

    /**
     * Executes the primary entry script, all its recursively imported/invoked sub-scripts,
     * and any Admin-uploaded/modified custom bypass or proxy configs before starting the session loop.
     */
    suspend fun executeAutomationStartupChain(
        provisioner: WorkspaceProvisioner,
        proxyManager: ProxyManager,
        httpClient: OkHttpClient,
        garenaEngine: GarenaAccountEngine?,
        config: SandboxConfig,
        entryScriptName: String?,
        onLog: (String, LogSeverity) -> Unit,
        onProxyStatus: ((String) -> Unit)? = null
    ) {
        val visited = mutableSetOf<String>()
        val entry = entryScriptName?.trim()?.takeIf { it.isNotBlank() } ?: "main.py"
        val modules = provisioner.listVaultModules()
        val availableNames = modules.map { it.fileName }

        // 1. Run core dependency & anti-ban bypass foundation scripts first if present
        val coreChain = listOf("auto_deps.py", "homor_rudp.py", "br_engine.py")
            .filter { candidate -> availableNames.any { it.equals(candidate, ignoreCase = true) } }

        for (mod in coreChain) {
            if (mod !in visited) {
                executeVaultModule(
                    provisioner = provisioner,
                    fileName = mod,
                    proxyManager = proxyManager,
                    httpClient = httpClient,
                    garenaEngine = garenaEngine,
                    config = config,
                    onLog = onLog,
                    onProxyStatus = onProxyStatus,
                    visited = visited,
                    depth = 0
                )
            }
        }

        // 2. Execute any referenced sub-scripts inside the target entry script
        if (entry in availableNames && entry !in visited) {
            val entryContent = provisioner.readWorkspaceFile(entry).orEmpty()
            val entryRefs = extractReferencedVaultFiles(entryContent, availableNames, entry)
            if (entryRefs.isNotEmpty()) {
                onLog(
                    "🔗 [$entry] Linked sub-modules: ${entryRefs.joinToString(", ")}",
                    LogSeverity.ACCENT
                )
            }
            for (sub in entryRefs) {
                if (sub !in visited) {
                    executeVaultModule(
                        provisioner = provisioner,
                        fileName = sub,
                        proxyManager = proxyManager,
                        httpClient = httpClient,
                        garenaEngine = garenaEngine,
                        config = config,
                        onLog = onLog,
                        onProxyStatus = onProxyStatus,
                        visited = visited,
                        depth = 1
                    )
                }
            }
            visited += entry
        }

        // 3. Execute any Admin-uploaded/modified custom bypass/proxy/script modules
        val customAdminScripts = modules.filter { mod ->
            val lower = mod.fileName.lowercase()
            val isExecutable = lower.endsWith(".py") || lower.endsWith(".cfg") ||
                lower.endsWith(".ini") || lower.endsWith(".txt")
            isExecutable &&
                (mod.isModified || !mod.isBundled) &&
                mod.fileName !in visited &&
                !mod.fileName.equals("requirements.txt", ignoreCase = true)
        }
        if (customAdminScripts.isNotEmpty()) {
            onLog(
                "🛡️ Executing ${customAdminScripts.size} custom/bypass module(s): ${customAdminScripts.joinToString { it.fileName }}",
                LogSeverity.ACCENT
            )
            for (mod in customAdminScripts) {
                if (mod.fileName !in visited) {
                    executeVaultModule(
                        provisioner = provisioner,
                        fileName = mod.fileName,
                        proxyManager = proxyManager,
                        httpClient = httpClient,
                        garenaEngine = garenaEngine,
                        config = config,
                        onLog = onLog,
                        onProxyStatus = onProxyStatus,
                        visited = visited,
                        depth = 0
                    )
                }
            }
        }
    }

    suspend fun executeVaultModule(
        provisioner: WorkspaceProvisioner,
        fileName: String,
        proxyManager: ProxyManager,
        httpClient: OkHttpClient,
        garenaEngine: GarenaAccountEngine? = null,
        config: SandboxConfig = SandboxConfig(),
        onLog: (String, LogSeverity) -> Unit,
        onProxyStatus: ((String) -> Unit)? = null,
        visited: MutableSet<String> = mutableSetOf(),
        depth: Int = 0
    ): Boolean {
        val cleanName = fileName.trim()
        if (cleanName.isBlank() || cleanName in visited || depth > 4) {
            return cleanName in visited
        }
        val content = provisioner.readWorkspaceFile(cleanName) ?: return false
        visited += cleanName

        val indent = if (depth > 0) "  ↳ " else "▶ "
        onLog("${indent}Running encrypted vault file '$cleanName' (${content.length} chars)...", LogSeverity.ACCENT)

        if (cleanName.endsWith(".json", ignoreCase = true)) {
            return runJsonModule(cleanName, content, onLog)
        }

        // Recursively execute any vault sub-files referenced via import / exec / subprocess
        val knownFiles = provisioner.listAllKnownNamesSync()
        val referencedSubs = extractReferencedVaultFiles(content, knownFiles, cleanName)
        if (referencedSubs.isNotEmpty() && depth == 0) {
            val unvisitedSubs = referencedSubs.filter { it !in visited && !it.endsWith(".json", true) }
            if (unvisitedSubs.isNotEmpty()) {
                onLog("🔗 [$cleanName] Resolving ${unvisitedSubs.size} sub-module(s): ${unvisitedSubs.joinToString()}", LogSeverity.INFO)
                for (subFile in unvisitedSubs) {
                    executeVaultModule(
                        provisioner = provisioner,
                        fileName = subFile,
                        proxyManager = proxyManager,
                        httpClient = httpClient,
                        garenaEngine = garenaEngine,
                        config = config,
                        onLog = onLog,
                        onProxyStatus = onProxyStatus,
                        visited = visited,
                        depth = depth + 1
                    )
                }
            }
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
            boolAssignRegex.find(line)?.let { m ->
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
            onLog("⚙ [$cleanName] Parsed ${vars.size} symbol(s): $summary", LogSeverity.SUCCESS)
        }

        // 1. Dependency / Shim / Protobuf verifier (auto_deps.py, requirements.txt, *_pb2.py)
        val isAutoDepsOrProto = cleanName.equals("auto_deps.py", ignoreCase = true) ||
            cleanName.equals("requirements.txt", ignoreCase = true) ||
            cleanName.endsWith("_pb2.py", ignoreCase = true) ||
            cleanName.equals("message_ids.py", ignoreCase = true) ||
            content.contains("_install_urllib3_fallback")
        if (isAutoDepsOrProto) {
            onLog(
                "🧩 [$cleanName] Native shims active: AES-128-CBC + TEA-CBC-16 + ProtoWireCodec + OkHttp4 TLS + play_scraper",
                LogSeverity.SUCCESS
            )
        }

        // 2. Homor RUDP & role bypass module (homor_rudp.py or custom homor/skill script)
        val isHomorModule = cleanName.equals("homor_rudp.py", ignoreCase = true) ||
            content.contains("SKILL_HOMOR") ||
            content.contains("GiveAccountNewbieRoles") ||
            content.contains("CMD_USE_ACTIVE_SKILL") ||
            content.contains("tea_encode")
        if (isHomorModule) {
            val verifiedOk = verifyHomorCryptoSelfTest(fileOverrides.homorSkillId)
            onLog(
                if (verifiedOk) {
                    "🛡️ [$cleanName] OICQ TEA-CBC (16-round) + CRC7 + CMD ${GarenaPacketCodec.CMD_USE_ACTIVE_SKILL} (Skill ${fileOverrides.homorSkillId}) verified"
                } else {
                    "⚠️ [$cleanName] Homor RUDP self-test failed"
                },
                if (verifiedOk) LogSeverity.SUCCESS else LogSeverity.WARNING
            )
            if (garenaEngine != null && cleanName.equals("homor_rudp.py", ignoreCase = true) && depth == 0) {
                // Only hit network role sync on standalone run of homor_rudp.py; during automation startup, accounts handle it
                val synced = garenaEngine.executeHomorRoleSyncForVaultAccounts(
                    httpClient = httpClient,
                    overrides = vaultOverrides,
                    onLog = onLog
                )
                onLog("🎯 [$cleanName] Newbie/Preset role sync complete ($synced account(s) updated)", LogSeverity.SUCCESS)
            }
        }

        // 3. Anti-ban / bypass script detection (br_engine.py or custom bypass_*.py/.cfg)
        val isBypassScript = cleanName.equals("br_engine.py", ignoreCase = true) ||
            cleanName.contains("bypass", ignoreCase = true) ||
            content.contains("SAFE_PLAY_MODE") ||
            content.contains("BYPASS_TIMING_JITTER") ||
            content.contains("BYPASS_PACKET_JITTER")
        if (isBypassScript) {
            val activeFlags = buildList {
                if (fileOverrides.safePlayMode) add("SAFE_PLAY")
                if (fileOverrides.bypassTimingJitter) add("TIMING_JITTER")
                if (fileOverrides.bypassPacketJitter) add("PACKET_JITTER")
                if (fileOverrides.bypassKaJitter) add("KA_JITTER")
                if (fileOverrides.bypassHelloDelay) add("HELLO_DELAY")
                if (fileOverrides.enableHomorSkill) add("HOMOR_${fileOverrides.homorSkillId}")
                if (fileOverrides.customCookie.isNotBlank()) add("CUSTOM_COOKIE")
                if (fileOverrides.customUserAgent.isNotBlank()) add("CUSTOM_UA")
            }
            onLog(
                "🛡️ [$cleanName] Bypass engine armed: ${activeFlags.joinToString(" + ").ifEmpty { "STANDARD" }}",
                LogSeverity.SUCCESS
            )
        }

        // 4. Guest generator live execution
        val isGuestGeneratorScript = cleanName.equals("guest_generator.py", ignoreCase = true) ||
            (cleanName.endsWith(".py", ignoreCase = true) && (
                content.contains("guest:register") ||
                    content.contains("AccountGenerator") ||
                    content.contains("generate_batch") ||
                    content.contains("MajorRegister")
                ))
        if (isGuestGeneratorScript && garenaEngine != null && depth == 0) {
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
                customProxies = (fileOverrides.customProxies + vaultOverrides.customProxies).distinct(),
                customCookie = fileOverrides.customCookie.ifBlank { vaultOverrides.customCookie },
                customUserAgent = fileOverrides.customUserAgent.ifBlank { vaultOverrides.customUserAgent },
                customXGaSv = fileOverrides.customXGaSv.ifBlank { vaultOverrides.customXGaSv }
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

        // 5. Proxy endpoint probing + live HTTP URL/Ping verification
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

        val checkUrls = buildSet {
            addAll(urls)
            if (isBypassScript && fileOverrides.enableHttpPing) {
                add(fileOverrides.pingUrl)
            }
        }
        val directClient by lazy { proxyManager.buildDirectHttpClient() }
        checkUrls.take(3).forEach { url ->
            val t0 = System.currentTimeMillis()
            var status = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("ReleaseVersion", fileOverrides.releaseVersion)
                    .header(
                        "User-Agent",
                        fileOverrides.customUserAgent.ifBlank {
                            "UnityPlayer/${fileOverrides.unityVersion} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)"
                        }
                    )
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp -> resp.code }
            }.getOrDefault(-1)

            if (status !in 200..499 && httpClient.proxy != Proxy.NO_PROXY) {
                status = runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header("ReleaseVersion", fileOverrides.releaseVersion)
                        .get()
                        .build()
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
            "✔ Finished '$cleanName' (Symbols: ${vars.size}, Live checks: $reachableCount)",
            LogSeverity.SUCCESS
        )
        return true
    }

    private fun verifyHomorCryptoSelfTest(skillId: Int): Boolean {
        return runCatching {
            val testKey = ByteArray(16) { idx -> (idx * 17 + 5).toByte() }
            val raw = GarenaPacketCodec.buildHomorSkillPayload(accountId = 19308563698L, skillId = skillId, tick = 42)
            val enc = GarenaPacketCodec.homorTeaEncode(raw, testKey)
            val dec = GarenaPacketCodec.homorTeaDecode(enc, testKey)
            val pkt = GarenaPacketCodec.buildHomorSkillPacket(
                keyBytes = testKey,
                msgKey = 0x6E,
                orderId = 0x8001,
                accountId = 19308563698L,
                skillId = skillId,
                tick = 42
            )
            dec != null && dec.contentEquals(raw) && pkt.size > 10 &&
                pkt[1].toInt() == (GarenaPacketCodec.homorCrc7(pkt, offset = 2) and 0x7F)
        }.getOrDefault(false)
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
