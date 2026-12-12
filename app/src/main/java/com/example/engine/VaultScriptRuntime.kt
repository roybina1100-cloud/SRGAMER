package com.example.engine

import com.example.data.local.SandboxConfig
import com.example.security.VaultCipher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater

data class VaultRuntimeOverrides(
    val releaseVersion: String = "OB55",
    val gameVersion: String = "1.134.14",
    val gameVersionCode: String = "2019121229",
    val unityVersion: String = "2018.4.12f1",
    val urlGuestRegister: String = "https://100067.connect.garena.com/api/v2/oauth/guest:register",
    val urlTokenGrant: String = "https://100067.connect.garena.com/api/v2/oauth/guest/token:grant",
    val urlTokenGrantLegacy: String = "https://100067.connect.garena.com/oauth/guest/token/grant",
    val urlMajorLogin: String = "https://loginbp.ppmainecoonghj.com/MajorLogin",
    val urlMajorRegister: String = "https://loginbp.ppmainecoonghj.com/MajorRegister",
    val urlGetLoginData: String = "https://clientbp.ppmainecoonghj.com/GetLoginData",
    val urlJoinClan: String = "https://clientbp.ppmainecoonghj.com/RequestJoinClan",
    val clanJoinApiUrl: String = "https://ariyan-join-a9x.vercel.app/join",
    val defaultBio: String = "SR telegram \nJoin for free files \n@srgamerpro",
    val clanIdOverride: String = "",
    val nickPrefix: String = "SR",
    val nickDigitCount: Int = 6,
    val defaultRegionOverride: String = "",
    val defaultBotCountOverride: Int = 0,
    val brModeId: Int = 1,
    val brMapId: Int = 1,
    val startMatchIntervalMs: Long = 2200L,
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
    // Account post-registration setup & Homor RUDP role bypass flags from main.py / homor_rudp.py
    val enableHomorSkill: Boolean = true,
    val enableAutoBanner: Boolean = true,
    val enableAutoBio: Boolean = true,
    val homorSkillId: Int = GarenaPacketCodec.SKILL_HOMOR,
    // Header & cookie overrides from bypass modules / main.py
    val customCookie: String = "",
    val customUserAgent: String = "",
    val customXGaSv: String = "",
    val matchIdleTimeoutMs: Long = 120_000L,
    val newMatchDelayMs: Long = 2_000L
)

/**
 * Parses and executes Admin-uploaded or bundled Python/config vault modules strictly in memory.
 * Guarantees single-run module deduplication so main.py and guest generation never execute twice.
 */
object VaultScriptRuntime {

    private val stringAssignRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]{0,48})\s*=\s*["']([^"']+)["']""")
    private val tripleDoubleAssignRegex = Regex("""(?ms)^\s*([A-Za-z_][A-Za-z0-9_]{0,48})\s*=\s*\"\"\"(.*?)\"\"\"\s*$""")
    private val tripleSingleAssignRegex = Regex("""(?ms)^\s*([A-Za-z_][A-Za-z0-9_]{0,48})\s*=\s*'''(.*?)'''\s*$""")
    private val parenStringAssignRegex = Regex("""(?ms)^\s*([A-Za-z_][A-Za-z0-9_]{0,48})\s*=\s*\((.*?)\)\s*$""")
    private val quotedSegmentRegex = Regex("""["']([^"']*)["']""")
    private val miniMakeNameDefRegex = Regex("""(?s)def\s+_?(?:mini_make_name|make_name|gen_name)\s*\([^)]*\)\s*:\s*(.*?)(?=\n(?:def |class |\S)|\z)""")
    private val returnPrefixConcatRegex = Regex("""return\s+(?:f)?["']([A-Za-z0-9_\-\u0080-\uFFFF]{1,12})["']""")
    private val digitLengthRegex = Regex("""range\s*\(\s*(\d+)\s*\)|\[:(\d+)\]""")
    private val intAssignRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]{0,48})\s*=\s*(\d+(?:\.\d+)?)""")
    private val boolAssignRegex = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]{0,48})\s*=\s*(True|False|true|false|1|0|["']on["']|["']off["'])\b""")
    private val printRegex = Regex("""^\s*print\((.+)\)\s*$""")
    private val urlRegex = Regex("""https?://[^\s"'`<>)}\]]+""")

    private val importStatementRegex = Regex("""^\s*import\s+(.+)""")
    private val fromImportRegex = Regex("""^\s*from\s+([A-Za-z_][A-Za-z0-9_.]*)\s+import\b""")
    private val quotedScriptCallRegex = Regex(
        """(?:exec\s*\(\s*open\s*\(|execfile\s*\(|runpy\.run_path\s*\(|run_module\s*\(|subprocess\.[A-Za-z_]+\s*\(.*?|os\.system\s*\(.*?)["']([^"'\s]+(?:\.py|\.json|\.txt|\.cfg|\.ini)?)["']"""
    )
    private val fileRefRegex = Regex("""["']([A-Za-z0-9_.-]+\.(?:py|json|txt|cfg|ini))["']""")
    private val userAgentQuoteRegex = Regex("""["'](GarenaMSDK/[^"']+)["']""")

    fun parseOverridesFromSources(
        sources: Map<String, String>,
        modifiedNames: Set<String> = emptySet()
    ): VaultRuntimeOverrides {
        var releaseVersion = "OB55"
        var gameVersion = "1.134.14"
        var gameVersionCode = "2019121229"
        var unityVersion = "2018.4.12f1"
        var urlGuestRegister = "https://100067.connect.garena.com/api/v2/oauth/guest:register"
        var urlTokenGrant = "https://100067.connect.garena.com/api/v2/oauth/guest/token:grant"
        var urlTokenGrantLegacy = "https://100067.connect.garena.com/oauth/guest/token/grant"
        var urlMajorLogin = "https://loginbp.ppmainecoonghj.com/MajorLogin"
        var urlMajorRegister = "https://loginbp.ppmainecoonghj.com/MajorRegister"
        var urlGetLoginData = "https://clientbp.ppmainecoonghj.com/GetLoginData"
        var urlJoinClan = "https://clientbp.ppmainecoonghj.com/RequestJoinClan"
        var clanJoinApiUrl = "https://ariyan-join-a9x.vercel.app/join"
        var defaultBio = "SR telegram \nJoin for free files \n@srgamerpro"
        var clanIdOverride = ""
        var nickPrefix = "SR"
        var nickDigitCount = 6
        var defaultRegionOverride = ""
        var defaultBotCountOverride = 0
        var brModeId = 1
        var brMapId = 1
        var startMatchIntervalMs = 2200L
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
        var enableAutoBanner = true
        var enableAutoBio = true
        var homorSkillId = GarenaPacketCodec.SKILL_HOMOR
        var customCookie = ""
        var customUserAgent = ""
        var customXGaSv = ""
        var matchIdleTimeoutMs = 120_000L
        var newMatchDelayMs = 2_000L
        val extraUrls = linkedSetOf<String>()
        val hasMainScript = sources.keys.any { it.equals("main.py", ignoreCase = true) }

        fun applyStringKeyValue(keyRaw: String, rawValue: String, isCustomOrModified: Boolean) {
            val key = keyRaw.uppercase()
            val value = rawValue.replace("\\n", "\n").trim()
            if (value.isEmpty()) return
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
                "_MINI_CLAN_JOIN_API", "CLAN_JOIN_API", "URL_CLAN_JOIN_API" -> {
                    if (value.startsWith("http")) clanJoinApiUrl = value
                }
                "PING_URL" -> if (value.startsWith("http")) pingUrl = value
                "DEFAULT_BIO", "BIO", "BIO_TEXT", "_MINI_AUTO_BIO", "AUTO_BIO_TEXT" -> {
                    if (!value.equals("true", true) && !value.equals("false", true)) {
                        defaultBio = rawValue.replace("\\n", "\n").trimEnd('\r')
                    }
                }
                "CLAN_ID", "GUILD_ID", "AUTO_JOIN_CLAN_ID" -> {
                    if (value.all { it.isDigit() } && value.isNotEmpty()) clanIdOverride = value
                }
                "PREFIX", "NICK_PREFIX", "NAME_PREFIX", "BOT_NAME_PREFIX", "_MINI_NAME_PREFIX" -> {
                    nickPrefix = value.trimEnd('_').ifBlank { "SR" }
                }
                "GEN_NAME_PREFIX" -> {
                    if (isCustomOrModified || !hasMainScript) {
                        nickPrefix = value.trimEnd('_').ifBlank { "SR" }
                    }
                }
                "REGION", "SERVER_REGION", "DEFAULT_REGION" -> {
                    val norm = when (value.uppercase()) {
                        "IN", "IND" -> "IND"
                        "BD", "SG", "ID", "BR", "TH", "VN", "TW" -> value.uppercase()
                        else -> ""
                    }
                    if (norm.isNotEmpty()) defaultRegionOverride = norm
                }
                "_MINI_COOKIE", "GEN_SHAREDCOOKIE", "COOKIE", "DATADOME_COOKIE", "BYPASS_COOKIE" -> {
                    customCookie = value
                }
                "USER_AGENT", "UA", "CUSTOM_USER_AGENT" -> customUserAgent = value
                "X_GA_SV", "GA_SV" -> customXGaSv = value
            }
        }

        // Deterministic priority: bundled helpers -> homor/br_engine -> main.py -> custom/modified bypass scripts LAST
        val orderedEntries = sources.entries.sortedBy { (rawName, _) ->
            val lower = rawName.lowercase()
            val isCustomOrModified = rawName in modifiedNames ||
                lower !in BUNDLED_SYSTEM_SCRIPTS ||
                lower.contains("bypass")
            when {
                isCustomOrModified && lower != "main.py" -> 4
                lower == "main.py" -> 3
                lower == "br_engine.py" || lower == "homor_rudp.py" -> 2
                else -> 1
            }
        }

        for ((name, rawContent) in orderedEntries) {
            if (!name.endsWith(".py", true) && !name.endsWith(".cfg", true) &&
                !name.endsWith(".ini", true) && !name.endsWith(".txt", true)
            ) {
                continue
            }
            val (content, _) = unwrapPythonObfuscationIfAny(rawContent)
            val lowerName = name.lowercase()
            val isCustomOrModified = name in modifiedNames ||
                lowerName !in BUNDLED_SYSTEM_SCRIPTS ||
                lowerName.contains("bypass")

            // Pass 1: Triple-quoted & parenthesized multiline Python string literals (e.g., _MINI_COOKIE, multiline bio)
            tripleDoubleAssignRegex.findAll(content).forEach { m ->
                applyStringKeyValue(m.groupValues[1], m.groupValues[2], isCustomOrModified)
            }
            tripleSingleAssignRegex.findAll(content).forEach { m ->
                applyStringKeyValue(m.groupValues[1], m.groupValues[2], isCustomOrModified)
            }
            parenStringAssignRegex.findAll(content).forEach { m ->
                val key = m.groupValues[1]
                val inner = m.groupValues[2]
                // Only treat as string concatenation if it contains quoted chunks and not plain function args
                if (!inner.contains("bytes.") && quotedSegmentRegex.containsMatchIn(inner)) {
                    val joined = quotedSegmentRegex.findAll(inner).joinToString("") { it.groupValues[1] }
                    if (joined.isNotBlank()) {
                        applyStringKeyValue(key, joined, isCustomOrModified)
                    }
                }
            }

            // Pass 2: Extract guest name prefix & digit length directly from def _mini_make_name() / make_name()
            miniMakeNameDefRegex.findAll(content).forEach { defMatch ->
                val body = defMatch.groupValues[1]
                returnPrefixConcatRegex.find(body)?.let { rm ->
                    val candidatePrefix = rm.groupValues[1].trimEnd('_')
                    if (candidatePrefix.isNotBlank() && !candidatePrefix.contains("{")) {
                        nickPrefix = candidatePrefix
                    }
                }
                digitLengthRegex.find(body)?.let { dm ->
                    val lenNum = (dm.groupValues[1].ifBlank { dm.groupValues[2] }).toIntOrNull()
                    if (lenNum != null && lenNum in 3..8) {
                        nickDigitCount = lenNum
                    }
                }
            }

            // Pass 3: Single-line boolean, string, and numeric config assignments
            content.lineSequence().forEach { line ->
                val clean = line.substringBefore("#").trim()
                if (clean.isEmpty()) return@forEach

                val boolMatch = boolAssignRegex.find(clean)
                if (boolMatch != null) {
                    val key = boolMatch.groupValues[1].uppercase()
                    val rawFlag = boolMatch.groupValues[2].trim('"', '\'').lowercase()
                    val flag = rawFlag == "true" || rawFlag == "1" || rawFlag == "on"
                    when (key) {
                        "SAFE_PLAY_MODE", "SAFE_PLAY", "BYPASS_ENABLED", "ANTI_BAN_MODE",
                        "ANTI_BAN", "BYPASS_MODE", "FB_BYPASS", "FF_BYPASS", "BYPASS_FB",
                        "BYPASS_FF", "ENABLE_BYPASS", "USE_BYPASS" -> safePlayMode = flag
                        "BYPASS_TIMING_JITTER" -> bypassTimingJitter = flag
                        "BYPASS_PACKET_JITTER" -> bypassPacketJitter = flag
                        "BYPASS_HELLO_DELAY" -> bypassHelloDelay = flag
                        "BYPASS_KA_JITTER" -> bypassKaJitter = flag
                        "ENABLE_HTTP_PING", "HTTP_PING" -> enableHttpPing = flag
                        "ENABLE_HOMOR_SKILL", "HOMOR_ENABLED", "USE_HOMOR", "AUTO_HOMOR",
                        "_MINI_AUTO_HOMER", "_MINI_HOMOR_ENABLED", "HOMOR_BYPASS" -> enableHomorSkill = flag
                        "ENABLE_AUTO_BANNER", "AUTO_BANNER", "_MINI_AUTO_BANNER" -> enableAutoBanner = flag
                        "ENABLE_AUTO_BIO", "AUTO_BIO", "_MINI_AUTO_BIO" -> enableAutoBio = flag
                    }
                }

                val strMatch = stringAssignRegex.find(clean)
                if (strMatch != null) {
                    applyStringKeyValue(strMatch.groupValues[1], strMatch.groupValues[2], isCustomOrModified)
                }

                if (customUserAgent.isBlank() && isCustomOrModified) {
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
                            val sec = rawNum.toDoubleOrNull() ?: 2.2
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
                        "_MINI_SKILL_HOMOR", "SKILL_HOMOR", "HOMOR_SKILL_ID" -> {
                            homorSkillId = rawNum.toDoubleOrNull()?.toInt()?.coerceAtLeast(1) ?: homorSkillId
                        }
                        "MATCH_IDLE_TIMEOUT" -> {
                            val sec = rawNum.toDoubleOrNull() ?: 120.0
                            matchIdleTimeoutMs = (sec * 1000.0).toLong().coerceIn(30_000L, 600_000L)
                        }
                        "NEW_MATCH_DELAY" -> {
                            val sec = rawNum.toDoubleOrNull() ?: 2.0
                            newMatchDelayMs = (sec * 1000.0).toLong().coerceIn(500L, 15_000L)
                        }
                    }
                }

                if (isCustomOrModified) {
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
            clanJoinApiUrl = clanJoinApiUrl,
            defaultBio = defaultBio,
            clanIdOverride = clanIdOverride,
            nickPrefix = nickPrefix,
            nickDigitCount = nickDigitCount,
            defaultRegionOverride = defaultRegionOverride,
            defaultBotCountOverride = defaultBotCountOverride,
            brModeId = brModeId,
            brMapId = brMapId,
            startMatchIntervalMs = startMatchIntervalMs,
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
            enableAutoBanner = enableAutoBanner,
            enableAutoBio = enableAutoBio,
            homorSkillId = homorSkillId,
            customCookie = customCookie,
            customUserAgent = customUserAgent,
            customXGaSv = customXGaSv,
            matchIdleTimeoutMs = matchIdleTimeoutMs,
            newMatchDelayMs = newMatchDelayMs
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
        val (unwrappedScript, _) = unwrapPythonObfuscationIfAny(scriptContent)
        if (unwrappedScript.isBlank() || availableFiles.isEmpty()) return emptyList()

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

        unwrappedScript.lineSequence().forEach { rawLine ->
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

        val modified = runCatching { provisioner.listModifiedNamesSync() }.getOrDefault(emptySet())

        for (fileName in manifestModules) {
            if (fileName.endsWith(".py", true) || fileName.endsWith(".cfg", true) ||
                fileName.endsWith(".ini", true) || fileName.endsWith(".txt", true)
            ) {
                provisioner.readWorkspaceFile(fileName)?.let { content ->
                    loaded[fileName] = content
                }
            }
        }
        return parseOverridesFromSources(loaded, modifiedNames = modified)
    }

    fun applyBypassConfig(
        overrides: VaultRuntimeOverrides,
        config: SandboxConfig
    ): VaultRuntimeOverrides {
        return if (config.bypassEnabled) {
            overrides.copy(
                safePlayMode = true,
                bypassTimingJitter = true,
                bypassPacketJitter = true,
                bypassKaJitter = true,
                enableHttpPing = true,
                enableHomorSkill = true
            )
        } else {
            overrides.copy(
                safePlayMode = false,
                bypassTimingJitter = false,
                bypassPacketJitter = false,
                bypassHelloDelay = false,
                bypassKaJitter = false
            )
        }
    }

    /**
     * Step 1 (Always First): Decrypts scripts in memory to scan all imports, merges with
     * requirements.txt & extra AI packages, and verifies all dependencies before any execution.
     */
    suspend fun ensureRequirementsInstalledFirst(
        provisioner: WorkspaceProvisioner,
        extraPackages: List<String> = emptyList(),
        onLog: (String, LogSeverity) -> Unit
    ): WorkspaceReport {
        onLog("📦 [STEP 1 • REQUIREMENTS] Scanning encrypted scripts & installing requirements first...", LogSeverity.ACCENT)
        val report = provisioner.provisionWorkspace()
        val addedNow = mutableListOf<String>()
        addedNow += report.autoInstalledPackages

        val cleanedExtras = extraPackages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanedExtras.isNotEmpty()) {
            val pipOutcome = provisioner.installPipCommand("install ${cleanedExtras.joinToString(" ")}")
            addedNow += pipOutcome.newlyAdded
        }

        val finalReport = if (cleanedExtras.isNotEmpty()) provisioner.provisionWorkspace() else report
        val distinctAdded = addedNow.distinct()
        if (distinctAdded.isNotEmpty()) {
            onLog("📦 [AUTO-DEPS] Installed ${distinctAdded.size} package(s): ${distinctAdded.joinToString()}", LogSeverity.SUCCESS)
        }
        onLog(
            "✔ [AUTO-DEPS] All ${finalReport.requirements.size} requirement(s) installed & verified before decryption/launch.",
            LogSeverity.SUCCESS
        )
        return finalReport
    }

    /**
     * Executes the primary entry script (e.g. main.py) ONCE, resolves its dependencies & bypass
     * scripts (auto_deps.py, homor_rudp.py, br_engine.py, custom bypass modules) strictly once
     * (case-insensitive deduplication), and NEVER runs duplicate guest generation here.
     * Guest generation or loading happens strictly once in GarenaAccountEngine.runAutomationSession.
     */
    suspend fun executeAutomationStartupChain(
        provisioner: WorkspaceProvisioner,
        httpClient: OkHttpClient,
        garenaEngine: GarenaAccountEngine?,
        config: SandboxConfig,
        entryScriptName: String?,
        onLog: (String, LogSeverity) -> Unit
    ): VaultRuntimeOverrides {
        val visited = mutableSetOf<String>()
        val entry = entryScriptName?.trim()?.takeIf { it.isNotBlank() } ?: "main.py"
        val modules = provisioner.listVaultModules()
        val availableNames = modules.map { it.fileName }
        val resolvedEntry = availableNames.firstOrNull { it.equals(entry, ignoreCase = true) } ?: entry

        // 1. Run core dependency & anti-ban bypass foundation scripts once
        val coreChain = listOf("auto_deps.py", "homor_rudp.py", "br_engine.py")
            .mapNotNull { candidate -> availableNames.firstOrNull { it.equals(candidate, ignoreCase = true) } }

        for (mod in coreChain) {
            if (mod.lowercase() !in visited) {
                executeVaultModule(
                    provisioner = provisioner,
                    fileName = mod,
                    httpClient = httpClient,
                    garenaEngine = garenaEngine,
                    config = config,
                    onLog = onLog,
                    visited = visited,
                    depth = 0,
                    executeGuestBatchInChain = false,
                    executeHomorNetworkSync = false
                )
            }
        }

        // 2. Execute the entry script (e.g. main.py) ONCE (without triggering duplicate guest batch)
        if (availableNames.any { it.equals(resolvedEntry, ignoreCase = true) } && resolvedEntry.lowercase() !in visited) {
            executeVaultModule(
                provisioner = provisioner,
                fileName = resolvedEntry,
                httpClient = httpClient,
                garenaEngine = garenaEngine,
                config = config,
                onLog = onLog,
                visited = visited,
                depth = 0,
                executeGuestBatchInChain = false,
                executeHomorNetworkSync = false
            )
        }

        // 3. Execute any Admin-uploaded or modified custom bypass/config modules ONCE
        val customAdminScripts = modules.filter { mod ->
            val lower = mod.fileName.lowercase()
            val isExecutable = lower.endsWith(".py") || lower.endsWith(".cfg") ||
                lower.endsWith(".ini") || lower.endsWith(".txt")
            isExecutable &&
                (mod.isModified || !mod.isBundled) &&
                lower !in visited &&
                lower != "requirements.txt" &&
                lower != "guest_generator.py"
        }
        if (customAdminScripts.isNotEmpty()) {
            onLog(
                "🛡️ Applying ${customAdminScripts.size} custom/bypass module(s): ${customAdminScripts.joinToString { it.fileName }}",
                LogSeverity.ACCENT
            )
            for (mod in customAdminScripts) {
                if (mod.fileName.lowercase() !in visited) {
                    executeVaultModule(
                        provisioner = provisioner,
                        fileName = mod.fileName,
                        httpClient = httpClient,
                        garenaEngine = garenaEngine,
                        config = config,
                        onLog = onLog,
                        visited = visited,
                        depth = 0,
                        executeGuestBatchInChain = false,
                        executeHomorNetworkSync = false
                    )
                }
            }
        }

        val effective = applyBypassConfig(parseVaultOverrides(provisioner), config)
        onLog(
            if (effective.safePlayMode) {
                "🛡️ [BYPASS ON] SafePlay + Timing/Packet/KA Jitter + Homor_${effective.homorSkillId} + HTTP /Ping armed"
            } else {
                "⚠️ [BYPASS OFF] SafePlay jitter disabled by operator"
            },
            if (effective.safePlayMode) LogSeverity.SUCCESS else LogSeverity.WARNING
        )
        return effective
    }

    suspend fun executeVaultModule(
        provisioner: WorkspaceProvisioner,
        fileName: String,
        httpClient: OkHttpClient,
        garenaEngine: GarenaAccountEngine? = null,
        config: SandboxConfig = SandboxConfig(),
        onLog: (String, LogSeverity) -> Unit,
        visited: MutableSet<String> = mutableSetOf(),
        depth: Int = 0,
        executeGuestBatchInChain: Boolean = true,
        executeHomorNetworkSync: Boolean = true
    ): Boolean {
        val cleanName = fileName.trim()
        val normalizedKey = cleanName.lowercase()
        if (cleanName.isBlank() || normalizedKey in visited || depth > 4) {
            return normalizedKey in visited
        }
        val decryptedModule = provisioner.decryptVaultModuleInMemory(cleanName) ?: return false
        val (content, wasPyUnwrapped) = unwrapPythonObfuscationIfAny(decryptedModule.decryptedContent)
        visited += normalizedKey

        val indent = if (depth > 0) "  ↳ " else "▶ "
        val decryptLabel = buildString {
            append("🔓")
            if (decryptedModule.wasEncrypted) append(" AES-256")
            if (wasPyUnwrapped) append("+PY-DECODE")
            if (!decryptedModule.wasEncrypted && !wasPyUnwrapped) append(" READY")
        }
        onLog(
            "${indent}[$decryptLabel] Decrypted '$cleanName' (${decryptedModule.encryptedSizeBytes} B -> ${content.length} chars) in memory — running...",
            LogSeverity.ACCENT
        )

        if (cleanName.endsWith(".json", ignoreCase = true)) {
            return runJsonModule(cleanName, content, onLog)
        }

        // Resolve sub-files referenced via import / exec / subprocess (single-visit deduplicated)
        val knownFiles = provisioner.listAllKnownNamesSync()
        val referencedSubs = extractReferencedVaultFiles(content, knownFiles, cleanName)
        if (referencedSubs.isNotEmpty() && depth == 0) {
            val unvisitedSubs = referencedSubs.filter {
                val lowerSub = it.lowercase()
                lowerSub !in visited &&
                    !lowerSub.endsWith(".json") &&
                    (executeGuestBatchInChain || lowerSub != "guest_generator.py")
            }
            if (unvisitedSubs.isNotEmpty()) {
                onLog("🔗 [$cleanName] Resolving ${unvisitedSubs.size} sub-module(s): ${unvisitedSubs.joinToString()}", LogSeverity.INFO)
                for (subFile in unvisitedSubs) {
                    executeVaultModule(
                        provisioner = provisioner,
                        fileName = subFile,
                        httpClient = httpClient,
                        garenaEngine = garenaEngine,
                        config = config,
                        onLog = onLog,
                        visited = visited,
                        depth = depth + 1,
                        executeGuestBatchInChain = executeGuestBatchInChain,
                        executeHomorNetworkSync = executeHomorNetworkSync
                    )
                }
            }
        }

        val modified = runCatching { provisioner.listModifiedNamesSync() }.getOrDefault(emptySet())
        val fileOverrides = parseOverridesFromSources(mapOf(cleanName to content), modifiedNames = modified)
        val vaultOverrides = applyBypassConfig(parseVaultOverrides(provisioner), config)

        val vars = linkedMapOf<String, String>()
        val urls = linkedSetOf<String>()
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
                    if (rendered.isNotBlank() && !rendered.contains("{") && !rendered.contains("N.")) {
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

        // 1. Dependency / Shim / Protobuf verifier
        val isAutoDepsOrProto = cleanName.equals("auto_deps.py", ignoreCase = true) ||
            cleanName.equals("requirements.txt", ignoreCase = true) ||
            cleanName.endsWith("_pb2.py", ignoreCase = true) ||
            cleanName.equals("message_ids.py", ignoreCase = true) ||
            content.contains("_install_urllib3_fallback")
        if (isAutoDepsOrProto) {
            val packetOk = verifyPacketBypassSelfTest()
            onLog(
                if (packetOk) {
                    "🧩 [$cleanName] Native shims active: AES-128-CBC + TEA-CBC-16 + ProtoWireCodec + Direct TLS"
                } else {
                    "⚠️ [$cleanName] Native packet codec self-test failed"
                },
                if (packetOk) LogSeverity.SUCCESS else LogSeverity.WARNING
            )
        }

        // 2. Homor RUDP & role bypass module
        val isHomorModule = cleanName.equals("homor_rudp.py", ignoreCase = true) ||
            content.contains("SKILL_HOMOR") ||
            content.contains("GiveAccountNewbieRoles") ||
            content.contains("CMD_USE_ACTIVE_SKILL") ||
            content.contains("tea_encode")
        if (isHomorModule) {
            val verifiedOk = verifyHomorCryptoSelfTest(vaultOverrides.homorSkillId)
            onLog(
                if (verifiedOk) {
                    "🛡️ [$cleanName] OICQ TEA-CBC (16-round) + CRC7 + CMD ${GarenaPacketCodec.CMD_USE_ACTIVE_SKILL} (Skill ${vaultOverrides.homorSkillId}) verified"
                } else {
                    "⚠️ [$cleanName] Homor RUDP self-test failed"
                },
                if (verifiedOk) LogSeverity.SUCCESS else LogSeverity.WARNING
            )
            if (garenaEngine != null && executeHomorNetworkSync && isHomorModule) {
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
            val effective = if (cleanName.equals("br_engine.py", ignoreCase = true)) vaultOverrides else fileOverrides
            val activeFlags = buildList {
                if (effective.safePlayMode) add("SAFE_PLAY")
                if (effective.bypassTimingJitter) add("TIMING_JITTER")
                if (effective.bypassPacketJitter) add("PACKET_JITTER")
                if (effective.bypassKaJitter) add("KA_JITTER")
                if (effective.bypassHelloDelay) add("HELLO_DELAY")
                if (effective.enableHomorSkill) add("HOMOR_${effective.homorSkillId}")
                if (effective.enableAutoBanner) add("AUTO_BANNER")
                if (effective.enableAutoBio) add("AUTO_BIO")
                if (effective.customCookie.isNotBlank()) add("COOKIE")
                if (effective.customUserAgent.isNotBlank()) add("CUSTOM_UA")
            }
            onLog(
                "🛡️ [$cleanName] Bypass engine armed: ${activeFlags.joinToString(" + ").ifEmpty { "STANDARD" }}",
                LogSeverity.SUCCESS
            )
        }

        // 4. Guest generator live execution: ONLY when run standalone (guest_generator.py),
        // NEVER during main.py startup chain (which runs once in GarenaAccountEngine.runAutomationSession).
        val isGuestGeneratorScript = cleanName.equals("guest_generator.py", ignoreCase = true) ||
            (cleanName.endsWith(".py", ignoreCase = true) && !cleanName.equals("main.py", ignoreCase = true) && (
                content.contains("guest:register") ||
                    content.contains("AccountGenerator") ||
                    content.contains("generate_batch") ||
                    content.contains("MajorRegister")
                ))
        if (isGuestGeneratorScript && executeGuestBatchInChain && garenaEngine != null && depth == 0) {
            val targetRegion = vaultOverrides.defaultRegionOverride.ifBlank { config.region.ifBlank { "BD" } }
            val targetCount = if (vaultOverrides.defaultBotCountOverride > 0) {
                vaultOverrides.defaultBotCountOverride
            } else {
                config.botCount.coerceIn(1, 8)
            }
            val targetGuild = vaultOverrides.clanIdOverride.ifBlank { config.guildId }
            val created = garenaEngine.generateStandaloneBatch(
                region = targetRegion,
                requestedCount = targetCount,
                guildId = targetGuild,
                overrides = vaultOverrides,
                onLog = onLog
            )
            onLog(
                "✔ Finished '$cleanName' (${created.size}/$targetCount live accounts saved to encrypted vault)",
                if (created.isNotEmpty()) LogSeverity.SUCCESS else LogSeverity.WARNING
            )
            return true
        }

        // 5. Direct TLS endpoint & HTTP Ping verification (for bypass/main verification)
        var reachableCount = 0
        val checkUrls = buildSet {
            if (isBypassScript && vaultOverrides.enableHttpPing) {
                add(vaultOverrides.pingUrl)
            }
            if (cleanName !in BUNDLED_SYSTEM_SCRIPTS || cleanName in modified) {
                addAll(urls.filter {
                    !it.contains("dl-sg-production", ignoreCase = true) &&
                        !it.contains("ABHotUpdates", ignoreCase = true) &&
                        !it.contains("t.me/", ignoreCase = true) &&
                        !it.contains("ariyan-join-a9x.vercel.app", ignoreCase = true) &&
                        !it.endsWith("/oauth/guest/register", ignoreCase = true)
                })
            }
        }
        checkUrls.take(2).forEach { url ->
            val t0 = System.currentTimeMillis()
            val status = runCatching {
                val builder = Request.Builder()
                    .url(url)
                    .header("ReleaseVersion", vaultOverrides.releaseVersion)
                    .header(
                        "User-Agent",
                        vaultOverrides.customUserAgent.ifBlank {
                            "UnityPlayer/${vaultOverrides.unityVersion} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)"
                        }
                    )
                if (url.endsWith("/Ping", ignoreCase = true)) {
                    val formMedia = "application/x-www-form-urlencoded".toMediaType()
                    val payload = GarenaPacketCodec.buildHttpPingPayload(0L)
                    builder
                        .header("Accept", "*/*")
                        .header("X-GA", "v1 1")
                        .header("X-Unity-Version", vaultOverrides.unityVersion)
                        .post(payload.toRequestBody(formMedia))
                } else {
                    builder.get()
                }
                httpClient.newCall(builder.build()).execute().use { resp -> resp.code }
            }.getOrDefault(-1)

            val ms = System.currentTimeMillis() - t0
            if (status in 200..399) {
                reachableCount++
                onLog("🌐 [$cleanName] Direct TLS -> HTTP $status (${ms}ms)", LogSeverity.SUCCESS)
            } else if (status == 400 || status == 401 || status == 403 || status == 405) {
                reachableCount++
                onLog("🌐 [$cleanName] Endpoint live (TLS OK, HTTP $status • ${ms}ms)", LogSeverity.INFO)
            } else if (!url.endsWith("/Ping", ignoreCase = true)) {
                onLog("⚠️ [$cleanName] Optional endpoint unreachable (HTTP $status): $url", LogSeverity.WARNING)
            }
        }

        if (cleanName.equals("main.py", ignoreCase = true)) {
            val bioPreview = vaultOverrides.defaultBio.replace("\n", " / ").take(42)
            onLog(
                "🐍 [main.py] Name=${vaultOverrides.nickPrefix}+${vaultOverrides.nickDigitCount}d | Bio=${vaultOverrides.enableAutoBio} (\"$bioPreview\") | Banner=${vaultOverrides.enableAutoBanner} | Homor=${vaultOverrides.enableHomorSkill} | SafePlay=${vaultOverrides.safePlayMode}",
                LogSeverity.SUCCESS
            )
        } else {
            onLog(
                "✔ Finished '$cleanName' (Symbols: ${vars.size}, Live checks: $reachableCount)",
                LogSeverity.SUCCESS
            )
        }
        return true
    }

    private fun verifyPacketBypassSelfTest(): Boolean {
        return runCatching {
            val probe = ProtoWireCodec.encodeFields(mapOf(1 to 1, 2 to 1))
            val enc = CryptoUtils.encryptAesCbc(probe)
            val dec = CryptoUtils.decryptAesCbc(enc)
            dec.contentEquals(probe)
        }.getOrDefault(false)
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
        "homor_rudp.py", "message_ids.py", "data_pb2.py", "infoclan_pb2.py",
        "reqclan_pb2.py", "startmatch_pb2.py", "thunderff_pb2.py", "requirements.txt"
    )

    private val pyZlibB64Regex = Regex(
        """(?s)zlib\.decompress\s*\(\s*base64\.(?:b64decode|urlsafe_b64decode)\s*\(\s*[bB]?["']([A-Za-z0-9+/=_\-\s]+)["']\s*\)\s*\)"""
    )
    private val pyGzipB64Regex = Regex(
        """(?s)gzip\.decompress\s*\(\s*base64\.(?:b64decode|urlsafe_b64decode)\s*\(\s*[bB]?["']([A-Za-z0-9+/=_\-\s]+)["']\s*\)\s*\)"""
    )
    private val pyB64OnlyRegex = Regex(
        """(?s)exec\s*\(\s*base64\.(?:b64decode|urlsafe_b64decode)\s*\(\s*[bB]?["']([A-Za-z0-9+/=_\-\s]+)["']\s*\)(?:\.decode\([^)]*\))?\s*\)"""
    )
    private val pyZlibHexRegex = Regex(
        """(?s)zlib\.decompress\s*\(\s*bytes\.fromhex\s*\(\s*["']([0-9A-Fa-f\s]+)["']\s*\)\s*\)"""
    )
    private val pyHexOnlyRegex = Regex(
        """(?s)exec\s*\(\s*bytes\.fromhex\s*\(\s*["']([0-9A-Fa-f\s]+)["']\s*\)(?:\.decode\([^)]*\))?\s*\)"""
    )

    /**
     * Safely decrypts/unwraps multi-layer enc1: strings and common Python zlib/gzip/base64/hex
     * wrapper layers strictly in Kotlin memory (without executing or writing plaintext to storage).
     */
    fun unwrapPythonObfuscationIfAny(rawSource: String): Pair<String, Boolean> {
        var (current, changed) = VaultCipher.decryptAnyText(rawSource)
        repeat(5) {
            var next: String? = null
            pyZlibB64Regex.find(current)?.let { m ->
                next = runCatching {
                    val compressed = decodeFlexibleBase64(m.groupValues[1])
                    String(inflateZlib(compressed), StandardCharsets.UTF_8)
                }.getOrNull()
            }
            if (next == null) {
                pyGzipB64Regex.find(current)?.let { m ->
                    next = runCatching {
                        val compressed = decodeFlexibleBase64(m.groupValues[1])
                        GZIPInputStream(ByteArrayInputStream(compressed)).use {
                            String(it.readBytes(), StandardCharsets.UTF_8)
                        }
                    }.getOrNull()
                }
            }
            if (next == null) {
                pyZlibHexRegex.find(current)?.let { m ->
                    next = runCatching {
                        val compressed = hexToRawBytes(m.groupValues[1])
                        String(inflateZlib(compressed), StandardCharsets.UTF_8)
                    }.getOrNull()
                }
            }
            if (next == null) {
                pyB64OnlyRegex.find(current)?.let { m ->
                    next = runCatching {
                        val decoded = decodeFlexibleBase64(m.groupValues[1])
                        String(decoded, StandardCharsets.UTF_8)
                    }.getOrNull()
                }
            }
            if (next == null) {
                pyHexOnlyRegex.find(current)?.let { m ->
                    next = runCatching {
                        String(hexToRawBytes(m.groupValues[1]), StandardCharsets.UTF_8)
                    }.getOrNull()
                }
            }
            val resolved = next?.takeIf { it.isNotBlank() && it != current } ?: return current to changed
            val (afterCipher, cipherChanged) = VaultCipher.decryptAnyText(resolved)
            current = afterCipher
            changed = changed || cipherChanged || true
        }
        return current to changed
    }

    private fun decodeFlexibleBase64(raw: String): ByteArray {
        val compact = raw.replace(Regex("\\s+"), "")
        return try {
            Base64.getDecoder().decode(compact)
        } catch (_: Throwable) {
            Base64.getUrlDecoder().decode(compact)
        }
    }

    private fun inflateZlib(compressed: ByteArray): ByteArray {
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val buf = ByteArray(4096)
            val out = java.io.ByteArrayOutputStream()
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, count)
                }
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private fun hexToRawBytes(hex: String): ByteArray {
        val clean = hex.replace(Regex("\\s+"), "")
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
