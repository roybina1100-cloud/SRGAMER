package com.example.engine

import com.example.data.local.SandboxConfig

class CommandProcessor(
    private val provisioner: WorkspaceProvisioner,
    private val repository: WorkspaceDataRepository
) {
    suspend fun execute(
        rawCommand: String,
        config: SandboxConfig,
        isUnlocked: Boolean,
        onLog: (String, LogSeverity) -> Unit,
        onStartRequested: (targetScriptName: String?, autoload: Boolean) -> Unit,
        onRunStandaloneScript: (fileName: String) -> Unit,
        onStopRequested: () -> Unit,
        onRestartRequested: () -> Unit,
        onClearConsole: () -> Unit,
        onVerifyKey: suspend (String) -> Unit,
        onBypassToggle: suspend (Boolean) -> Unit = {},
        onRequirementsSynced: suspend () -> Unit = {},
        onAiCommand: (autoStart: Boolean) -> Unit = {},
        onFixCommand: suspend (mode: String) -> Unit = {}
    ) {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) return
        onLog("$ $cmd", LogSeverity.COMMAND)

        val parts = cmd.split(Regex("\\s+"))
        val head = parts.first().lowercase()
        val tailArgs = parts.drop(1)
        val arg = tailArgs.joinToString(" ").trim()

        when (head) {
            "help", "?" -> {
                onLog("Available commands:", LogSeverity.ACCENT)
                onLog("  ls                              - check encrypted vault modules", LogSeverity.INFO)
                onLog("  pip install -r requirements.txt - auto-install & verify all deps", LogSeverity.INFO)
                onLog("  fix [deps|vault|start]          - auto-repair deps, vault, tokens & anti-ban", LogSeverity.INFO)
                onLog("  bypass on / bypass off          - toggle anti-ban SafePlay bypass", LogSeverity.INFO)
                onLog("  bypass <file.py>                - verify & run anti-ban / homor bypass", LogSeverity.INFO)
                onLog("  python main.py [--autoload]     - execute bundled or uploaded script", LogSeverity.INFO)
                onLog("  ai check / ai start             - AI inspect deps & scripts then auto-start", LogSeverity.INFO)
                onLog("  accounts                        - list verified guest accounts", LogSeverity.INFO)
                onLog("  clans / glory                   - show clan glory stats & history", LogSeverity.INFO)
                onLog("  verify <KEY>                    - activate a license key", LogSeverity.INFO)
                onLog("  start / stop / restart / status / clear", LogSeverity.INFO)
            }
            "ls", "dir" -> {
                val report = provisioner.provisionWorkspace()
                report.installedFiles.forEach { fileName ->
                    onLog("  🔒 ${fileName.padEnd(22)} [AES-256 LOCKED]", LogSeverity.INFO)
                }
                onLog("✔ Total: ${report.installedFiles.size} modules sealed in encrypted vault", LogSeverity.SUCCESS)
            }
            "fix", "repair", "doctor" -> {
                onFixCommand(arg.lowercase())
            }
            "pip", "pip3", "deps", "requirements" -> {
                val lowerArg = arg.lowercase()
                if (head == "pip" || head == "pip3") {
                    if (lowerArg.startsWith("install")) {
                        onLog("📦 [AUTO-DEPS] Resolving & installing Python runtime adapters...", LogSeverity.ACCENT)
                        val outcome = provisioner.installPipCommand(arg)
                        if (outcome.newlyAdded.isNotEmpty()) {
                            onLog("  + Installed new requirement(s): ${outcome.newlyAdded.joinToString()}", LogSeverity.SUCCESS)
                        }
                        outcome.installedPackages.forEach { req ->
                            onLog("  ✔ ${req.packageName.padEnd(22)} -> ${req.nativeRuntimeModule}", LogSeverity.SUCCESS)
                        }
                        onLog("✔ All ${outcome.installedPackages.size} requirements satisfied.", LogSeverity.SUCCESS)
                        onRequirementsSynced()
                        return
                    }
                }
                val report = provisioner.provisionWorkspace()
                if (report.autoInstalledPackages.isNotEmpty()) {
                    onLog("📦 [AUTO-DEPS] Auto-installed: ${report.autoInstalledPackages.joinToString()}", LogSeverity.SUCCESS)
                    onRequirementsSynced()
                }
                report.requirements.forEach { req ->
                    onLog("  ✔ ${req.packageName.padEnd(22)} -> ${req.nativeRuntimeModule}", LogSeverity.SUCCESS)
                }
            }
            "cat" -> {
                if (arg.isBlank()) {
                    onLog("Usage: cat <module>", LogSeverity.WARNING)
                } else {
                    onLog("🔒 Module '$arg' is strictly encrypted (never decrypted to disk or console).", LogSeverity.WARNING)
                }
            }
            "accounts" -> {
                val accounts = repository.loadAccounts()
                onLog("Loaded ${accounts.size} identities from encrypted vault:", LogSeverity.ACCENT)
                accounts.take(8).forEachIndexed { idx, acc ->
                    onLog(
                        "  [${idx + 1}] ${acc.name} | UID ${acc.uid} | ${acc.region} | Clan ${acc.clanId}",
                        LogSeverity.INFO
                    )
                }
                if (accounts.size > 8) {
                    onLog("  ... +${accounts.size - 8} more accounts ready in pool", LogSeverity.SUCCESS)
                }
            }
            "clans", "glory" -> {
                val glory = repository.loadGlorySnapshot()
                val clans = repository.loadClanHistory()
                onLog("🏆 Global Session Glory: ${glory.totalGlory} (Updated: ${glory.updatedAt})", LogSeverity.SUCCESS)
                clans.forEach { c ->
                    onLog(
                        "  Clan ${c.clanId}: Total ${c.latestTotalGlory} (+${c.totalGained}) | Weekly ${c.weeklyGlory}",
                        LogSeverity.INFO
                    )
                }
            }
            "verify" -> {
                if (arg.isBlank()) {
                    onLog("Usage: verify SR-XXXX-XXXX-XXXX-XXXX", LogSeverity.WARNING)
                } else {
                    onVerifyKey(arg)
                }
            }
            "start", "run", "python", "python3" -> {
                val parsed = parseLaunchArgs(tailArgs)
                if (parsed.bypassOverride != null) {
                    onBypassToggle(parsed.bypassOverride)
                }
                val defaultTarget = if (head == "python" || head == "python3") "main.py" else null
                val target = parsed.scriptName ?: defaultTarget
                if (target != null && !target.equals("main.py", true) && !target.equals("br_engine.py", true)) {
                    onRunStandaloneScript(target)
                } else {
                    onStartRequested(target, parsed.autoload)
                }
            }
            "bypass" -> {
                when (arg.lowercase()) {
                    "on", "enable", "true", "1" -> {
                        onBypassToggle(true)
                        onRunStandaloneScript("homor_rudp.py")
                    }
                    "off", "disable", "false", "0" -> {
                        onBypassToggle(false)
                    }
                    "status" -> {
                        val statusLabel = if (config.bypassEnabled) "ON (SafePlay + Jitter + Homor)" else "OFF"
                        onLog("🛡️ Anti-Ban Bypass Status: $statusLabel", if (config.bypassEnabled) LogSeverity.SUCCESS else LogSeverity.WARNING)
                    }
                    "" -> {
                        onBypassToggle(true)
                        onRunStandaloneScript("homor_rudp.py")
                    }
                    else -> onRunStandaloneScript(arg)
                }
            }
            "ai" -> {
                val sub = arg.lowercase()
                val autoStart = sub.contains("start") || sub.contains("run") || sub.contains("fix") || sub.isEmpty()
                onAiCommand(autoStart)
            }
            "stop" -> onStopRequested()
            "restart" -> onRestartRequested()
            "clear", "cls" -> onClearConsole()
            "whoami" -> onLog("guest@sr-termhost-vault", LogSeverity.INFO)
            "uname", "uname -a" -> onLog("Linux sr-termhost-arm64 Encrypted-Sandbox", LogSeverity.INFO)
            "status" -> {
                val keyState = if (isUnlocked) "KEY ACTIVE" else "KEY LOCKED"
                val bypassLabel = if (config.bypassEnabled) "BYPASS ON" else "BYPASS OFF"
                onLog(
                    "Status: $keyState | $bypassLabel | Region: ${config.region} | Bots: ${config.botCount} | Direct TLS",
                    LogSeverity.ACCENT
                )
            }
            else -> {
                onLog("sh: $head: command not found (type 'help' for commands)", LogSeverity.WARNING)
            }
        }
    }

    data class ParsedLaunchArgs(
        val scriptName: String?,
        val autoload: Boolean,
        val bypassOverride: Boolean?
    )

    companion object {
        fun parseLaunchArgs(args: List<String>): ParsedLaunchArgs {
            var script: String? = null
            var autoload = false
            var bypassOverride: Boolean? = null

            for (raw in args) {
                val tok = raw.trim()
                if (tok.isEmpty()) continue
                when {
                    tok.equals("--autoload", ignoreCase = true) || tok.equals("-a", ignoreCase = true) -> {
                        autoload = true
                    }
                    tok.equals("--bypass", ignoreCase = true) -> {
                        bypassOverride = true
                    }
                    tok.equals("--no-bypass", ignoreCase = true) -> {
                        bypassOverride = false
                    }
                    tok.startsWith("-") -> Unit // Strip python CLI flags such as -u, -B, -O
                    script == null -> {
                        script = tok.substringAfterLast("/")
                    }
                }
            }
            return ParsedLaunchArgs(scriptName = script, autoload = autoload, bypassOverride = bypassOverride)
        }
    }
}
