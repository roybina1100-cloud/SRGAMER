package com.example.data.remote

import android.util.Log
import com.example.data.local.SandboxConfig
import com.example.engine.VaultRuntimeOverrides
import com.example.engine.VaultScriptRuntime
import com.example.engine.WorkspaceProvisioner
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

private const val TAG = "VaultAiInspector"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

sealed interface AiUiState {
    data object Idle : AiUiState
    data object Loading : AiUiState
    data class Streaming(val statusText: String) : AiUiState
    data class Success(val report: AiPreflightReport) : AiUiState
    data class Error(val message: String) : AiUiState
}

data class AiPreflightReport(
    val howItWorks: String,
    val resolvedNickPrefix: String,
    val resolvedBioSummary: String,
    val requiredPackages: List<String>,
    val detectedIssues: List<String>,
    val fixesApplied: List<String>,
    val recommendBypassOn: Boolean,
    val recommendedRegion: String,
    val readyToStart: Boolean,
    val modelUsed: String
)

class VaultAiInspector {

    private val reportSchema = Schema.obj(
        properties = mapOf(
            "howItWorks" to Schema.string(description = "Short plain-language explanation of how main.py, br_engine.py, guest_generator.py, and bypass/guild modules will run"),
            "resolvedNickPrefix" to Schema.string(description = "Detected guest account name prefix from main.py or custom script"),
            "resolvedBioSummary" to Schema.string(description = "Detected auto-bio setting and short preview"),
            "requiredPackages" to Schema.array(
                items = Schema.string(),
                description = "Python pip packages required by the vault scripts"
            ),
            "detectedIssues" to Schema.array(
                items = Schema.string(),
                description = "Any configuration, bypass, guild-join, or script risks spotted"
            ),
            "fixesApplied" to Schema.array(
                items = Schema.string(),
                description = "Automatic fixes recommended or verified before starting"
            ),
            "recommendBypassOn" to Schema.boolean(description = "Whether anti-ban SafePlay bypass should be enabled"),
            "recommendedRegion" to Schema.string(description = "Recommended target region such as IND or BD"),
            "readyToStart" to Schema.boolean(description = "True when scripts and dependencies are ready for automated start")
        ),
        optionalProperties = listOf("detectedIssues", "fixesApplied")
    )

    private val sharedSystemInstruction = content {
        text(
            "You are an Android automation preflight inspector inside SR GAMER OWNER. " +
                "Inspect the summarized Python runtime scripts (main.py, br_engine.py, guest_generator.py, homor_rudp.py, requirements.txt, and any custom uploaded files). " +
                "Explain concisely how execution will work (requirements install -> guest registration with exact script name & bio -> banner & Homor loadout -> SafePlay anti-ban guild join -> BR squad match loop), " +
                "verify guest name prefix and auto-bio config, check bypass/anti-ban settings to avoid guild-join bans, and list all pip dependencies needed."
        )
    }

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = reportSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    // Primary: gemini-4-hydrogen with ThinkingLevel.LOW (MINIMAL throws HTTP 400)
    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = sharedSystemInstruction
        )
    }

    // Fallback: gemini-3.5-flash-lite with ThinkingLevel.MINIMAL
    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
            systemInstruction = sharedSystemInstruction
        )
    }

    suspend fun inspectAndDiagnose(
        provisioner: WorkspaceProvisioner,
        sandboxConfig: SandboxConfig,
        onStreamingStatus: (String) -> Unit
    ): AiPreflightReport {
        val prompt = buildInspectionPrompt(provisioner, sandboxConfig)
        val (jsonString, usedModel) = runWithFallback(primaryModel, fallbackModel) { model, modelLabel ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    onStreamingStatus("AI inspecting ($modelLabel)... ${buffer.length} chars")
                }
            }
            buffer.toString() to modelLabel
        }

        if (jsonString.isBlank()) {
            throw IllegalStateException("AI inspector returned an empty response.")
        }
        return parsePreflightReportJson(jsonString, usedModel)
    }

    private fun buildInspectionPrompt(
        provisioner: WorkspaceProvisioner,
        config: SandboxConfig
    ): String {
        val overrides: VaultRuntimeOverrides = VaultScriptRuntime.parseVaultOverrides(provisioner)
        val allFiles = provisioner.listAllKnownNamesSync()
        val modifiedFiles = provisioner.listModifiedNamesSync()
        val reqText = provisioner.readWorkspaceFile("requirements.txt").orEmpty().trim()
        val mainSnippet = extractScriptSummarySnippet(provisioner.readWorkspaceFile("main.py"))
        val brSnippet = extractScriptSummarySnippet(provisioner.readWorkspaceFile("br_engine.py"))
        val customSnippets = modifiedFiles
            .filter { it.endsWith(".py", true) || it.endsWith(".cfg", true) || it.endsWith(".ini", true) || it.endsWith(".txt", true) }
            .filter { !it.equals("requirements.txt", true) }
            .take(4)
            .joinToString("\n\n") { name ->
                "--- CUSTOM FILE: $name ---\n${extractScriptSummarySnippet(provisioner.readWorkspaceFile(name), maxLines = 45)}"
            }

        return buildString {
            appendLine("VAULT OVERVIEW:")
            appendLine("Files (${allFiles.size}): ${allFiles.joinToString()}")
            appendLine("User/Admin Modified: ${modifiedFiles.joinToString().ifBlank { "none" }}")
            appendLine("Current Sandbox Config: region=${config.region}, botCount=${config.botCount}, guildId=${config.guildId}, bypassEnabled=${config.bypassEnabled}, autoFallback=${config.autoFallback}")
            appendLine("Parsed Runtime Overrides:")
            appendLine("  nickPrefix=${overrides.nickPrefix}, nickDigitCount=${overrides.nickDigitCount}")
            appendLine("  enableAutoBio=${overrides.enableAutoBio}, defaultBio=${overrides.defaultBio.replace("\n", "\\n")}")
            appendLine("  enableAutoBanner=${overrides.enableAutoBanner}, enableHomorSkill=${overrides.enableHomorSkill}, homorSkillId=${overrides.homorSkillId}")
            appendLine("  safePlayMode=${overrides.safePlayMode}, timingJitter=${overrides.bypassTimingJitter}, packetJitter=${overrides.bypassPacketJitter}, kaJitter=${overrides.bypassKaJitter}, httpPing=${overrides.enableHttpPing}")
            appendLine("  releaseVersion=${overrides.releaseVersion}, gameVersion=${overrides.gameVersion}")
            appendLine()
            appendLine("--- requirements.txt ---")
            appendLine(reqText.ifBlank { "(empty)" })
            appendLine()
            if (mainSnippet.isNotBlank()) {
                appendLine("--- main.py (imports/config/setup) ---")
                appendLine(mainSnippet)
                appendLine()
            }
            if (brSnippet.isNotBlank()) {
                appendLine("--- br_engine.py (imports/config/bypass/clan) ---")
                appendLine(brSnippet)
                appendLine()
            }
            if (customSnippets.isNotBlank()) {
                appendLine(customSnippets)
            }
            appendLine("Return the JSON preflight diagnosis report now.")
        }
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel, String) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary, "gemini-4-hydrogen") }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary AI model timed out after ${PRIMARY_TIMEOUT_MS}ms; failing back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary AI model hit transient error; failing back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback, "gemini-3.5-flash-lite") }
    }

    companion object {
        fun isTransientServerMessage(rawMessage: String?): Boolean {
            val message = rawMessage.orEmpty().lowercase()
            if (message.isBlank()) return false
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }

        fun isTransientAiFailure(e: Throwable): Boolean {
            if (e is RequestTimeoutException || e is QuotaExceededException) {
                return true
            }
            if (e is ServerException) {
                return isTransientServerMessage(e.message)
            }
            return false
        }

        fun extractScriptSummarySnippet(source: String?, maxLines: Int = 55): String {
            if (source.isNullOrBlank()) return ""
            val (unwrapped, _) = VaultScriptRuntime.unwrapPythonObfuscationIfAny(source)
            val interesting = unwrapped.lineSequence()
                .map { it.trimEnd() }
                .filter { line ->
                    val t = line.trim()
                    t.startsWith("import ") ||
                        t.startsWith("from ") ||
                        t.contains("_MINI_") ||
                        t.contains("SAFE_PLAY") ||
                        t.contains("BYPASS") ||
                        t.contains("HOMOR") ||
                        t.contains("CLAN") ||
                        t.contains("GUILD") ||
                        t.contains("PREFIX") ||
                        t.contains("BIO") ||
                        t.contains("make_name") ||
                        t.startsWith("def _mini_make_name") ||
                        t.startsWith("return \"")
                }
                .take(maxLines)
                .toList()
            return if (interesting.isNotEmpty()) {
                interesting.joinToString("\n")
            } else {
                source.lineSequence().take(maxLines).joinToString("\n")
            }
        }

        private fun JsonObject.optStr(key: String, default: String = ""): String {
            val el = get(key) ?: return default
            return if (el.isJsonNull || !el.isJsonPrimitive) default else el.asString.orEmpty()
        }

        private fun JsonObject.optBool(key: String, default: Boolean): Boolean {
            val el = get(key) ?: return default
            return if (el.isJsonNull || !el.isJsonPrimitive) default else runCatching { el.asBoolean }.getOrDefault(default)
        }

        private fun JsonObject.optStrList(key: String): List<String> {
            val el = get(key) ?: return emptyList()
            if (!el.isJsonArray) return emptyList()
            return buildList {
                el.asJsonArray.forEach { item ->
                    if (!item.isJsonNull && item.isJsonPrimitive) {
                        val s = item.asString.trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
            }
        }

        fun parsePreflightReportJson(jsonString: String, modelUsed: String): AiPreflightReport {
            val obj = JsonParser.parseString(jsonString).asJsonObject
            return AiPreflightReport(
                howItWorks = obj.optStr("howItWorks").ifBlank { "Scripts verified and ready to execute." },
                resolvedNickPrefix = obj.optStr("resolvedNickPrefix", "SR").ifBlank { "SR" },
                resolvedBioSummary = obj.optStr("resolvedBioSummary", "Auto-Bio active").ifBlank { "Auto-Bio active" },
                requiredPackages = obj.optStrList("requiredPackages"),
                detectedIssues = obj.optStrList("detectedIssues"),
                fixesApplied = obj.optStrList("fixesApplied"),
                recommendBypassOn = obj.optBool("recommendBypassOn", true),
                recommendedRegion = obj.optStr("recommendedRegion", "IND").uppercase().ifBlank { "IND" },
                readyToStart = obj.optBool("readyToStart", true),
                modelUsed = modelUsed
            )
        }
    }
}
