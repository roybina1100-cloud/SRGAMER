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
        onStartRequested: (targetScriptName: String?) -> Unit,
        onRunStandaloneScript: (fileName: String) -> Unit,
        onStopRequested: () -> Unit,
        onRestartRequested: () -> Unit,
        onClearConsole: () -> Unit,
        onVerifyKey: suspend (String) -> Unit
    ) {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) return
        onLog("$ $cmd", LogSeverity.COMMAND)

        val parts = cmd.split(Regex("\\s+"))
        val head = parts.first().lowercase()
        val arg = parts.drop(1).joinToString(" ").trim()

        when (head) {
            "help", "?" -> {
                onLog("Available commands:", LogSeverity.ACCENT)
                onLog("  ls                  - check encrypted vault modules", LogSeverity.INFO)
                onLog("  pip list            - verify requirements & runtime modules", LogSeverity.INFO)
                onLog("  python <file.py>    - execute uploaded/bundled script module", LogSeverity.INFO)
                onLog("  bypass <file.py>    - verify & run anti-ban / homor bypass", LogSeverity.INFO)
                onLog("  accounts            - list verified guest accounts", LogSeverity.INFO)
                onLog("  clans / glory       - show clan glory stats & history", LogSeverity.INFO)
                onLog("  verify <KEY>        - activate a license key", LogSeverity.INFO)
                onLog("  start / stop / restart / status / clear", LogSeverity.INFO)
            }
            "ls", "dir" -> {
                val report = provisioner.provisionWorkspace()
                report.installedFiles.forEach { fileName ->
                    onLog("  🔒 ${fileName.padEnd(22)} [AES-256 LOCKED]", LogSeverity.INFO)
                }
                onLog("✔ Total: ${report.installedFiles.size} modules sealed in encrypted vault", LogSeverity.SUCCESS)
            }
            "pip", "deps", "requirements" -> {
                val report = provisioner.provisionWorkspace()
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
            "start", "run" -> {
                val target = arg.takeIf { it.isNotBlank() }
                if (target != null && !target.equals("main.py", true) && !target.equals("br_engine.py", true)) {
                    onRunStandaloneScript(target)
                } else {
                    onStartRequested(target)
                }
            }
            "python", "python3" -> {
                val target = arg.ifBlank { null }
                if (target != null && !target.equals("main.py", true) && !target.equals("br_engine.py", true)) {
                    onRunStandaloneScript(target)
                } else {
                    onStartRequested(target ?: "main.py")
                }
            }
            "bypass" -> {
                val target = arg.ifBlank { "homor_rudp.py" }
                onRunStandaloneScript(target)
            }
            "stop" -> onStopRequested()
            "restart" -> onRestartRequested()
            "clear", "cls" -> onClearConsole()
            "whoami" -> onLog("guest@sr-termhost-vault", LogSeverity.INFO)
            "uname", "uname -a" -> onLog("Linux sr-termhost-arm64 Encrypted-Sandbox", LogSeverity.INFO)
            "status" -> {
                val keyState = if (isUnlocked) "KEY ACTIVE" else "KEY LOCKED"
                onLog(
                    "Status: $keyState | Region: ${config.region} | Bots: ${config.botCount} | Direct TLS",
                    LogSeverity.ACCENT
                )
            }
            else -> {
                onLog("sh: $head: command not found (type 'help' for commands)", LogSeverity.WARNING)
            }
        }
    }
}
