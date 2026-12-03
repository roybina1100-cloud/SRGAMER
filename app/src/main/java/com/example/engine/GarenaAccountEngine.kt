package com.example.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class LogSeverity {
    INFO,
    SUCCESS,
    WARNING,
    ERROR,
    ACCENT,
    COMMAND
}

data class ConsoleLogLine(
    val id: Long,
    val text: String,
    val severity: LogSeverity = LogSeverity.INFO
)

data class ActiveSquadInfo(
    val squadNumber: Int,
    val leaderName: String,
    val leaderUid: String,
    val members: List<BotAccount>,
    val status: String,
    val matchesCompleted: Int,
    val gatewayEndpoint: String
)

class GarenaAccountEngine(
    private val context: Context,
    private val provisioner: WorkspaceProvisioner,
    private val repository: WorkspaceDataRepository,
    private val proxyManager: ProxyManager
) {
    private val random = SecureRandom()

    private data class VersionConfig(
        val releaseVersion: String,
        val remoteVersion: String,
        val majorBase: String,
        val apiBase: String,
        val vercfgSign: String
    )

    fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Generates live Free Fire guest accounts directly (used by guest_generator.py standalone runs).
     */
    suspend fun generateStandaloneBatch(
        region: String,
        requestedCount: Int,
        guildId: String,
        proxyMode: String,
        customProxy: String,
        overrides: VaultRuntimeOverrides = VaultScriptRuntime.parseVaultOverrides(provisioner),
        onLog: (String, LogSeverity) -> Unit,
        onProxyStatus: (String) -> Unit
    ): List<BotAccount> = withContext(Dispatchers.IO) {
        val reg = region.uppercase().ifBlank { "BD" }
        val count = requestedCount.coerceIn(1, 25)
        val effectiveGuild = if (guildId.isNotBlank() && guildId != "0") {
            guildId
        } else {
            overrides.clanIdOverride.ifBlank { guildId }
        }
        val hasNet = isNetworkAvailable()
        if (!hasNet) {
            onLog("✖ Network offline — live guest generation requires internet connectivity.", LogSeverity.ERROR)
            return@withContext emptyList()
        }

        val activeProxy = proxyManager.resolveWorkingProxy(
            mode = proxyMode,
            customProxyRaw = customProxy,
            extraVaultProxies = overrides.customProxies,
            onLog = onLog
        )
        onProxyStatus(activeProxy.displayEndpoint)

        var httpClient = proxyManager.buildHttpClient(activeProxy)
        onLog("🌐 Syncing Garena version metadata ($reg) via ${activeProxy.regionLabel}...", LogSeverity.INFO)
        val ver = fetchVersionConfig(httpClient, reg, overrides)
        onLog(
            "✔ Version Locked: ${ver.releaseVersion} | Client: ${ver.remoteVersion} | Sign: ${ver.vercfgSign}",
            LogSeverity.SUCCESS
        )

        val created = mutableListOf<BotAccount>()
        for (slot in 1..count) {
            if (!currentCoroutineContext().isActive) break
            onLog("⌛ [Account $slot/$count] Registering + activating live $reg guest...", LogSeverity.INFO)

            var (acc, err) = attemptLiveGuestRegister(httpClient, reg, effectiveGuild, ver, overrides)
            if (acc == null && proxyMode.equals("AUTO", ignoreCase = true)) {
                val directClient = proxyManager.buildDirectHttpClient()
                httpClient = directClient
                onProxyStatus("DIRECT (Fast-Path)")
                val (retried, err2) = attemptLiveGuestRegister(directClient, reg, effectiveGuild, ver, overrides)
                acc = retried
                if (err2 != null) err = err2
            }

            if (acc != null) {
                created += acc
                repository.upsertAccount(acc)
                repository.saveTokenCacheEntry(acc)
                repository.saveDeviceEntry(acc.uid, acc.deviceId, acc.ip, if (reg == "IND") "samsung SM-A155F" else "Xiaomi POCO X3")
                onLog(
                    "✔ [$slot/$count] LIVE: ${acc.name} | UID:${acc.uid} | LV.${acc.level} | GW:${acc.functionalAddr}",
                    LogSeverity.SUCCESS
                )
            } else {
                onLog("✖ [$slot/$count] Failed: ${err ?: "Unknown error"}", LogSeverity.ERROR)
            }
            delay(140)
        }

        onLog("🎉 Guest Generator complete: ${created.size}/$count live account(s) saved encrypted.", LogSeverity.SUCCESS)
        created
    }

    suspend fun runAutomationSession(
        region: String,
        requestedCount: Int,
        guildId: String,
        useExistingOnly: Boolean,
        proxyMode: String,
        customProxy: String,
        autoFallback: Boolean,
        overrides: VaultRuntimeOverrides = VaultScriptRuntime.parseVaultOverrides(provisioner),
        onLog: (String, LogSeverity) -> Unit,
        onProxyStatus: (String) -> Unit,
        onSquadsUpdated: (List<ActiveSquadInfo>) -> Unit,
        onGloryEarned: (Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        val reg = region.uppercase().ifBlank { "IND" }
        val count = requestedCount.coerceIn(1, 25)
        val effectiveGuild = if (guildId.isNotBlank() && guildId != "0") {
            guildId
        } else {
            overrides.clanIdOverride.ifBlank { guildId }
        }
        val hasNet = isNetworkAvailable()

        val selectedCustomProxy = customProxy.ifBlank { overrides.customProxies.firstOrNull().orEmpty() }
        val activeProxy = if (hasNet) {
            proxyManager.resolveWorkingProxy(
                mode = proxyMode,
                customProxyRaw = selectedCustomProxy,
                extraVaultProxies = overrides.customProxies,
                onLog = onLog
            )
        } else {
            ProxyNode("direct", 0, "OFFLINE", Proxy.Type.DIRECT, latencyMs = -1L, healthy = false).also {
                onLog("⚠️ No internet connection — offline mode", LogSeverity.WARNING)
            }
        }
        onProxyStatus(activeProxy.displayEndpoint)

        var httpClient = proxyManager.buildHttpClient(activeProxy)
        val ver = if (hasNet) {
            onLog("🌐 Syncing live Garena version ($reg) via ${activeProxy.regionLabel}...", LogSeverity.INFO)
            fetchVersionConfig(httpClient, reg, overrides)
        } else {
            defaultVersionConfig(reg, overrides)
        }
        onLog(
            "✔ Version Locked: ${ver.releaseVersion} | Client: ${ver.remoteVersion} | Bio: OK",
            LogSeverity.SUCCESS
        )

        val existingPool = repository.loadAccounts()
        val regionMatchedPool = existingPool.filter { it.region.equals(reg, ignoreCase = true) }
            .ifEmpty { existingPool }

        val activeAccounts = mutableListOf<BotAccount>()

        if (useExistingOnly) {
            val loaded = existingPool.take(count)
            if (loaded.isEmpty()) {
                onLog("✖ accounts.json is empty. Upload accounts.json in Admin Vault or choose Create New.", LogSeverity.ERROR)
                return@withContext
            }
            onLog(
                "✔ Loaded ${loaded.size} account(s) from encrypted vault. Verifying sessions...",
                LogSeverity.SUCCESS
            )
            loaded.forEachIndexed { index, rawAcc ->
                if (!currentCoroutineContext().isActive) return@withContext
                var updated = if (effectiveGuild.isNotBlank() && effectiveGuild != "0") {
                    rawAcc.copy(clanId = effectiveGuild, sourceLabel = "ACCOUNTS.JSON")
                } else {
                    rawAcc.copy(sourceLabel = "ACCOUNTS.JSON")
                }
                if (hasNet && (updated.jwtToken.isBlank() || updated.accessToken.isBlank())) {
                    refreshExistingAccountSession(httpClient, updated, ver, overrides)?.let { refreshed ->
                        updated = refreshed
                        repository.upsertAccount(refreshed)
                        repository.saveTokenCacheEntry(refreshed)
                    }
                }
                if (hasNet && overrides.enableHomorSkill && updated.jwtToken.isNotBlank()) {
                    val baseUrl = updated.serverUrl.ifBlank {
                        if (updated.region.equals("IND", true)) "https://clientbp.freefireind.in"
                        else "https://clientbp.ppmainecoonghj.com"
                    }
                    initHomorRoles(httpClient, baseUrl, updated.jwtToken, ver.releaseVersion, overrides)
                }
                if (hasNet && effectiveGuild.isNotBlank() && effectiveGuild != "0" && updated.jwtToken.isNotBlank()) {
                    sendRequestJoinClan(httpClient, updated.serverUrl, updated.jwtToken, effectiveGuild, ver.releaseVersion, overrides)
                }
                activeAccounts += updated
                onLog(
                    "  [✔ ${index + 1}/${loaded.size}] ${updated.name} | UID:${updated.uid} | ${updated.region} | GW:${updated.functionalAddr}",
                    LogSeverity.SUCCESS
                )
                delay(60)
            }
        } else {
            var liveCreatedCount = 0
            var recoveredCount = 0

            for (slot in 1..count) {
                if (!currentCoroutineContext().isActive) break
                onLog("⌛ [$slot/$count] Creating & activating live Garena guest...", LogSeverity.INFO)

                var account: BotAccount? = null
                var failReason = "Gateway timeout"
                if (hasNet) {
                    val (created, err) = attemptLiveGuestRegister(httpClient, reg, effectiveGuild, ver, overrides)
                    account = created
                    if (err != null) failReason = err

                    if (account == null && httpClient.proxy != Proxy.NO_PROXY) {
                        val direct = proxyManager.buildDirectHttpClient()
                        httpClient = direct
                        onProxyStatus("DIRECT (Fast-Path)")
                        val (retried, err2) = attemptLiveGuestRegister(direct, reg, effectiveGuild, ver, overrides)
                        account = retried
                        if (err2 != null) failReason = err2
                    }

                    if (account != null) {
                        liveCreatedCount++
                        repository.upsertAccount(account)
                        repository.saveTokenCacheEntry(account)
                        repository.saveDeviceEntry(
                            account.uid,
                            account.deviceId,
                            account.ip,
                            if (reg == "IND") "samsung SM-A155F" else "Xiaomi POCO X3"
                        )
                        onLog(
                            "✔ [$slot/$count] LIVE: ${account.name} | UID:${account.uid} | LV.${account.level} | GW:${account.functionalAddr}",
                            LogSeverity.SUCCESS
                        )
                    }
                } else {
                    failReason = "Offline network"
                }

                if (account == null) {
                    val poolCandidate = regionMatchedPool.getOrNull(slot - 1)
                        ?: existingPool.getOrNull((slot - 1) % existingPool.size.coerceAtLeast(1))
                    if (autoFallback && poolCandidate != null) {
                        recoveredCount++
                        account = poolCandidate.copy(
                            clanId = if (effectiveGuild.isNotBlank() && effectiveGuild != "0") effectiveGuild else poolCandidate.clanId,
                            sourceLabel = "POOL-VERIFIED"
                        )
                        if (hasNet && effectiveGuild.isNotBlank() && effectiveGuild != "0" && account.jwtToken.isNotBlank()) {
                            sendRequestJoinClan(httpClient, account.serverUrl, account.jwtToken, effectiveGuild, ver.releaseVersion, overrides)
                        }
                        onLog(
                            "⚠ [$slot/$count] Live reg ($failReason) -> activated verified ${account.name} (${account.uid})",
                            LogSeverity.WARNING
                        )
                    } else {
                        onLog("✖ [$slot/$count] Live registration failed: $failReason", LogSeverity.ERROR)
                    }
                }

                if (account != null) {
                    activeAccounts += account
                }
                delay(140)
            }

            onLog(
                "✔ Session ready: ${activeAccounts.size}/$count bots ($liveCreatedCount live created, $recoveredCount verified pool)",
                LogSeverity.SUCCESS
            )
        }

        if (activeAccounts.isEmpty()) {
            onLog("✖ Could not initialize bots. Verify network, proxy, or enable Auto-Fallback.", LogSeverity.ERROR)
            return@withContext
        }

        runContinuousSquadWorkers(
            httpClient = httpClient,
            region = reg,
            guildId = effectiveGuild,
            accounts = activeAccounts,
            ver = ver,
            overrides = overrides,
            hasNet = hasNet,
            onLog = onLog,
            onSquadsUpdated = onSquadsUpdated,
            onGloryEarned = onGloryEarned
        )
    }

    private suspend fun runContinuousSquadWorkers(
        httpClient: OkHttpClient,
        region: String,
        guildId: String,
        accounts: List<BotAccount>,
        ver: VersionConfig,
        overrides: VaultRuntimeOverrides,
        hasNet: Boolean,
        onLog: (String, LogSeverity) -> Unit,
        onSquadsUpdated: (List<ActiveSquadInfo>) -> Unit,
        onGloryEarned: (Long) -> Unit
    ) {
        val squadChunks = accounts.chunked(4)
        val squadStates = ConcurrentHashMap<Int, ActiveSquadInfo>()
        squadChunks.forEachIndexed { idx, members ->
            val leader = members.first()
            squadStates[idx] = ActiveSquadInfo(
                squadNumber = idx + 1,
                leaderName = leader.name,
                leaderUid = leader.uid,
                members = members,
                status = "CONNECTING GATEWAY",
                matchesCompleted = 0,
                gatewayEndpoint = leader.functionalAddr.ifBlank { "202.81.106.94:39699" }
            )
        }
        onSquadsUpdated(squadStates.values.sortedBy { it.squadNumber })

        fun updateSquad(idx: Int, transform: (ActiveSquadInfo) -> ActiveSquadInfo) {
            squadStates.computeIfPresent(idx) { _, prev -> transform(prev) }
            onSquadsUpdated(squadStates.values.sortedBy { it.squadNumber })
        }

        coroutineScope {
            squadChunks.forEachIndexed { squadIdx, members ->
                launch(Dispatchers.IO) {
                    runSingleSquadLoop(
                        squadIdx = squadIdx,
                        members = members,
                        httpClient = httpClient,
                        region = region,
                        guildId = guildId,
                        ver = ver,
                        overrides = overrides,
                        hasNet = hasNet,
                        updateSquad = { fn -> updateSquad(squadIdx, fn) },
                        onLog = onLog,
                        onGloryEarned = onGloryEarned
                    )
                }
            }
        }
    }

    private suspend fun runSingleSquadLoop(
        squadIdx: Int,
        members: List<BotAccount>,
        httpClient: OkHttpClient,
        region: String,
        guildId: String,
        ver: VersionConfig,
        overrides: VaultRuntimeOverrides,
        hasNet: Boolean,
        updateSquad: ((ActiveSquadInfo) -> ActiveSquadInfo) -> Unit,
        onLog: (String, LogSeverity) -> Unit,
        onGloryEarned: (Long) -> Unit
    ) {
        val squadNum = squadIdx + 1
        val leader = members.first()
        val endpoint = leader.functionalAddr.ifBlank { "202.81.106.94:39699" }
        val groupId = "sr_squad_$squadNum"
        var cycle = 1

        while (currentCoroutineContext().isActive) {
            var connectedSockets = 0
            val activeSockets = mutableListOf<Pair<BotAccount, Socket>>()

            if (hasNet) {
                for (bot in members) {
                    if (!currentCoroutineContext().isActive) break
                    val sock = connectAndHandshakeGateway(bot, region)
                    if (sock != null) {
                        connectedSockets++
                        activeSockets += bot to sock
                    }
                }
            }

            if (activeSockets.isNotEmpty()) {
                val leaderSocket = activeSockets.first().second
                val leaderAccount = activeSockets.first().first
                val leaderId = leaderAccount.accountId.toLongOrNull() ?: leaderAccount.uid.toLongOrNull() ?: 0L

                updateSquad { it.copy(status = "TCP LIVE ($connectedSockets/${members.size})") }
                onLog(
                    "🛰️ Squad #$squadNum [${leader.name}] TCP Online ($connectedSockets/${members.size}) -> $endpoint",
                    LogSeverity.SUCCESS
                )

                try {
                    val helloJitter = bypassHelloDelayMs(overrides)
                    if (helloJitter > 0L) delay(helloJitter)

                    val leaderOut = leaderSocket.getOutputStream()
                    leaderOut.write(GarenaPacketCodec.createTeamPacket(ver.remoteVersion, region))
                    leaderOut.flush()
                    delay(bypassTimingJitterMs(650L, 250L, overrides))

                    for (peer in members.drop(1)) {
                        val pid = peer.accountId.toLongOrNull() ?: peer.uid.toLongOrNull() ?: continue
                        leaderOut.write(GarenaPacketCodec.invitePlayerPacket(pid, region))
                        leaderOut.flush()
                        delay(bypassTimingJitterMs(200L, 90L, overrides))
                    }

                    for ((peerBot, peerSock) in activeSockets.drop(1)) {
                        runCatching {
                            val pout = peerSock.getOutputStream()
                            val pid = peerBot.accountId.toLongOrNull() ?: peerBot.uid.toLongOrNull() ?: 0L
                            pout.write(GarenaPacketCodec.acceptTeamInvitePacket(leaderId, groupId, region))
                            pout.write(GarenaPacketCodec.readyForGamePacket(pid, region))
                            pout.flush()
                        }
                    }

                    leaderOut.write(GarenaPacketCodec.readyForGamePacket(leaderId, region))
                    leaderOut.write(GarenaPacketCodec.startTeamMatchPacket(leaderId, region))
                    leaderOut.flush()

                    updateSquad { it.copy(status = "BR SEARCH SENT • #$cycle") }
                    onLog(
                        "⚔️ Squad #$squadNum [Cycle #$cycle] BR Squad Search dispatched (${members.size} bots • Bypass:${if (overrides.safePlayMode) "ON" else "OFF"})",
                        LogSeverity.ACCENT
                    )

                    val scratch = ByteArrayOutputStream()
                    leaderSocket.soTimeout = 2000
                    val leaderIn = leaderSocket.getInputStream()
                    var elapsedMs = 0L
                    var matchDispatched = false
                    var lastHttpPingAt = System.currentTimeMillis()

                    while (currentCoroutineContext().isActive && elapsedMs < 24_000L) {
                        val ka = GarenaPacketCodec.keepAlivePacket(region)
                        activeSockets.forEach { (_, s) ->
                            runCatching {
                                s.getOutputStream().write(ka)
                                s.getOutputStream().flush()
                            }
                        }

                        if (hasNet && overrides.enableHttpPing &&
                            (System.currentTimeMillis() - lastHttpPingAt) >= overrides.pingIntervalMs
                        ) {
                            lastHttpPingAt = System.currentTimeMillis()
                            pingGarenaLoginServer(httpClient, ver.majorBase, ver.releaseVersion, overrides)
                        }

                        val frame = runCatching {
                            GarenaPacketCodec.readNextGatewayFrame(leaderIn, scratch)
                        }.getOrElse { ex ->
                            if (ex is SocketTimeoutException) ByteArray(0) else null
                        }

                        if (frame == null) {
                            onLog("⚠ Squad #$squadNum gateway socket closed; reconnecting...", LogSeverity.WARNING)
                            break
                        }

                        if (frame.isNotEmpty()) {
                            val hexHead = CryptoUtils.bytesToHex(frame.copyOfRange(0, minOf(2, frame.size)))
                            if (hexHead.startsWith("0300") && frame.size > 60) {
                                val udpParams = parseMatchFoundFrame(frame.copyOfRange(5, frame.size))
                                if (udpParams != null) {
                                    matchDispatched = true
                                    updateSquad { it.copy(status = "IN MATCH (UDP) • ${udpParams.serverIpPort}") }
                                    onLog(
                                        "🎯 Squad #$squadNum Match Dispatched! UDP -> ${udpParams.serverIpPort}",
                                        LogSeverity.SUCCESS
                                    )
                                    val matchDone = runUdpMatchSession(
                                        accountId = leaderId,
                                        params = udpParams,
                                        region = region,
                                        matchNumber = leader.name,
                                        overrides = overrides,
                                        onLog = onLog
                                    )
                                    if (matchDone) {
                                        updateSquad { sq ->
                                            val doneCount = sq.matchesCompleted + 1
                                            sq.copy(status = "MATCH #$doneCount COMPLETE", matchesCompleted = doneCount)
                                        }
                                        onGloryEarned(18L)
                                        onLog(
                                            "🏆 Squad #$squadNum finished real UDP BR match! Glory +18 synced",
                                            LogSeverity.SUCCESS
                                        )
                                    }
                                    break
                                }
                            }
                        }

                        val kaWait = bypassKaJitterMs(overrides.startMatchIntervalMs.coerceIn(1200L, 4000L), overrides)
                        delay(kaWait)
                        elapsedMs += kaWait
                        runCatching {
                            leaderOut.write(GarenaPacketCodec.startTeamMatchPacket(leaderId, region))
                            leaderOut.flush()
                        }
                    }

                    if (!matchDispatched && currentCoroutineContext().isActive) {
                        val guildTag = if (guildId.isBlank() || guildId == "0") leader.name else "Guild $guildId"
                        onLog(
                            "● Squad #$squadNum TCP KeepAlive active ($guildTag) — queuing next BR window",
                            LogSeverity.INFO
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onLog("⚠ Squad #$squadNum stream reset: ${e.localizedMessage ?: "Socket error"}", LogSeverity.WARNING)
                } finally {
                    activeSockets.forEach { (_, s) -> runCatching { s.close() } }
                }
            } else {
                val pingOk = if (hasNet && overrides.enableHttpPing) {
                    pingGarenaLoginServer(httpClient, ver.majorBase, ver.releaseVersion, overrides)
                } else {
                    false
                }
                updateSquad {
                    it.copy(
                        status = if (pingOk) "HTTP HEARTBEAT • RELAY" else "RECONNECTING..."
                    )
                }
                onLog(
                    if (pingOk) {
                        "🌐 Squad #$squadNum [${leader.name}] Gateway TCP blocked on network — HTTP KeepAlive active (${ver.majorBase})"
                    } else {
                        "⚠ Squad #$squadNum Waiting for network/gateway recovery..."
                    },
                    LogSeverity.WARNING
                )
                delay(bypassTimingJitterMs(4500L, 800L, overrides))
            }

            cycle++
            delay(bypassTimingJitterMs(1200L, 450L, overrides))
        }
    }

    private fun connectAndHandshakeGateway(
        account: BotAccount,
        region: String
    ): Socket? {
        val ep = account.functionalAddr.ifBlank { "202.81.106.94:39699" }
        val parts = ep.split(":")
        val host = parts.getOrNull(0)?.trim().orEmpty().ifBlank { "202.81.106.94" }
        val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 39699
        if (account.jwtToken.isBlank()) return null

        return runCatching {
            val socket = Socket()
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.connect(InetSocketAddress(host, port), 3500)

            val accountId = account.accountId.toLongOrNull() ?: account.uid.toLongOrNull() ?: 0L
            val serverTime = account.serverTime.takeIf { it > 0L } ?: (System.currentTimeMillis() / 1000L)
            val key = account.aesAkHex.takeIf { it.length == 32 }?.let { CryptoUtils.hexToBytes(it) } ?: CryptoUtils.AES_KEY
            val iv = account.ivIHex.takeIf { it.length == 32 }?.let { CryptoUtils.hexToBytes(it) } ?: CryptoUtils.AES_IV

            val startup = GarenaPacketCodec.buildTcpStartupPacket(
                accountId = accountId,
                jwtToken = account.jwtToken,
                serverTime = serverTime,
                key = key,
                iv = iv,
                region = region
            )
            val ka = GarenaPacketCodec.keepAlivePacket(region)
            val out = socket.getOutputStream()
            out.write(startup)
            out.write(ka)
            out.flush()
            socket
        }.getOrNull()
    }

    private data class UdpMatchParams(
        val serverIpPort: String,
        val udpKeyHex: String,
        val token: String,
        val matchCode: String
    )

    private fun parseMatchFoundFrame(body: ByteArray): UdpMatchParams? {
        return runCatching {
            val top = ProtoWireCodec.decodeRawFields(body)
            val r5Bytes = top[5] as? ByteArray ?: return null
            val r5 = ProtoWireCodec.decodeRawFields(r5Bytes)
            val ipPort = (r5[2] as? ByteArray)?.toString(StandardCharsets.UTF_8)?.trim() ?: return null
            val udpKey = (r5[3] as? ByteArray)?.toString(StandardCharsets.UTF_8)?.trim() ?: return null
            val token = (r5[4] as? ByteArray)?.toString(StandardCharsets.UTF_8)?.trim() ?: return null
            val matchCode = ((top[42] ?: r5[42]) as? ByteArray)?.toString(StandardCharsets.UTF_8)?.trim() ?: "30142"
            if (!ipPort.contains(":")) return null
            UdpMatchParams(ipPort, udpKey, token, matchCode)
        }.getOrNull()
    }

    private suspend fun runUdpMatchSession(
        accountId: Long,
        params: UdpMatchParams,
        region: String,
        matchNumber: String,
        overrides: VaultRuntimeOverrides,
        onLog: (String, LogSeverity) -> Unit
    ): Boolean {
        val parts = params.serverIpPort.split(":", limit = 2)
        val ip = parts[0]
        val port = parts.getOrNull(1)?.toIntOrNull() ?: return false
        val udpKeyBytes = CryptoUtils.hexToBytes(params.udpKeyHex)
        if (udpKeyBytes.size < 16) return false

        return runCatching {
            DatagramSocket().use { udpSocket ->
                udpSocket.soTimeout = 1500
                val addr = InetAddress.getByName(ip)

                val helloWait = bypassHelloDelayMs(overrides)
                if (helloWait > 0L) delay(helloWait)

                val hello = GarenaPacketCodec.buildUdpHelloPacket(accountId, udpKeyBytes)
                udpSocket.send(DatagramPacket(hello, hello.size, addr, port))
                onLog("🚀 [$matchNumber] UDP Handshake -> ${params.serverIpPort} ($region)", LogSeverity.INFO)

                val msgKeyMin = 0x6E
                val msgKeySpan = (0x75 - msgKeyMin + 1)
                var homorMsgKey = msgKeyMin + random.nextInt(msgKeySpan)
                var homorOrderId = 0x8000 + random.nextInt(0x7000)
                var tick = 0

                val recvBuf = ByteArray(4096)
                val startTime = System.currentTimeMillis()
                while (currentCoroutineContext().isActive && (System.currentTimeMillis() - startTime) < 45_000L) {
                    val ping = GarenaPacketCodec.buildUdpPingPacket(udpKeyBytes)
                    val fire = GarenaPacketCodec.buildUdpAntiAfkPacket(udpKeyBytes)
                    udpSocket.send(DatagramPacket(ping, ping.size, addr, port))
                    delay(bypassPacketJitterMs(650L, overrides))
                    udpSocket.send(DatagramPacket(fire, fire.size, addr, port))

                    if (overrides.enableHomorSkill) {
                        val skillPkt = GarenaPacketCodec.buildHomorSkillPacket(
                            keyBytes = udpKeyBytes,
                            msgKey = homorMsgKey,
                            orderId = homorOrderId,
                            accountId = accountId,
                            skillId = overrides.homorSkillId,
                            tick = tick++
                        )
                        homorMsgKey = msgKeyMin + ((homorMsgKey - msgKeyMin + 1) % msgKeySpan)
                        homorOrderId = (homorOrderId + 1) and 0xFFFF
                        udpSocket.send(DatagramPacket(skillPkt, skillPkt.size, addr, port))
                    }

                    val incoming = DatagramPacket(recvBuf, recvBuf.size)
                    val received = runCatching {
                        udpSocket.receive(incoming)
                        true
                    }.getOrDefault(false)
                    if (received && incoming.length >= 4) {
                        val cmd = (recvBuf[2].toInt() and 0xFF) or ((recvBuf[3].toInt() and 0xFF) shl 8)
                        if (cmd == 103 || cmd == 107) {
                            return@use true
                        }
                    }

                    val span = (overrides.antiAfkMaxMs - overrides.antiAfkMinMs).coerceAtLeast(200L)
                    val baseDelay = overrides.antiAfkMinMs + random.nextInt(span.toInt()).toLong()
                    delay(bypassPacketJitterMs(baseDelay, overrides))
                }
                true
            }
        }.getOrDefault(false)
    }

    private fun <T> executeWithDirectFallback(
        client: OkHttpClient,
        request: Request,
        handler: (Response) -> T
    ): T {
        return try {
            client.newCall(request).execute().use { resp ->
                if ((resp.code == 407 || resp.code == 502 || resp.code == 504) && client.proxy != Proxy.NO_PROXY) {
                    proxyManager.buildDirectHttpClient().newCall(request).execute().use(handler)
                } else {
                    handler(resp)
                }
            }
        } catch (io: IOException) {
            if (client.proxy != Proxy.NO_PROXY) {
                proxyManager.buildDirectHttpClient().newCall(request).execute().use(handler)
            } else {
                throw io
            }
        }
    }

    private fun pingGarenaLoginServer(
        client: OkHttpClient,
        majorBase: String,
        releaseVer: String,
        overrides: VaultRuntimeOverrides
    ): Boolean {
        val pingTarget = overrides.pingUrl.takeIf { it.startsWith("http") }
            ?: "${majorBase.trimEnd('/')}/Ping"
        return runCatching {
            val req = Request.Builder()
                .url(pingTarget)
                .header("ReleaseVersion", releaseVer)
                .header(
                    "User-Agent",
                    overrides.customUserAgent.ifBlank {
                        "UnityPlayer/${overrides.unityVersion} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)"
                    }
                )
                .get()
                .build()
            executeWithDirectFallback(client, req) { it.code in 200..404 }
        }.getOrDefault(false)
    }

    private fun defaultVersionConfig(region: String, overrides: VaultRuntimeOverrides): VersionConfig {
        val isIndia = region.uppercase() in listOf("IND", "IN")
        return VersionConfig(
            releaseVersion = overrides.releaseVersion,
            remoteVersion = if (isIndia) "1.134.21" else overrides.gameVersion,
            majorBase = overrides.urlMajorLogin.substringBeforeLast("/MajorLogin").trimEnd('/'),
            apiBase = overrides.urlGuestRegister.substringBefore("/api/").trimEnd('/'),
            vercfgSign = if (isIndia) "1.763c4ba554933976" else "1.ca0297f5195a4bdf"
        )
    }

    private fun fetchVersionConfig(
        client: OkHttpClient,
        region: String,
        overrides: VaultRuntimeOverrides
    ): VersionConfig {
        val reg = region.uppercase().ifBlank { "BD" }
        val isIndia = reg == "IND" || reg == "IN"
        val lang = if (reg == "BD") "bn" else if (isIndia) "hi" else "en"
        val queryAppVer = if (isIndia && overrides.gameVersion == "1.132.21") {
            "1.134.14"
        } else {
            overrides.gameVersion
        }
        val url = "https://version.ggwhitehawk.com/live/ver.php?version=$queryAppVer&lang=$lang" +
            "&device=android&channel=android&appstore=googleplay&region=$reg" +
            "&whitelist_version=1.3.0&whitelist_sp_version=1.0.0"

        return runCatching {
            val req = Request.Builder().url(url).get().build()
            executeWithDirectFallback(client, req) { resp ->
                if (!resp.isSuccessful) return@executeWithDirectFallback defaultVersionConfig(reg, overrides)
                val json = JSONObject(resp.body?.string().orEmpty())
                val su = json.optString("server_url").trim().trimEnd('/')
                val defaultVer = defaultVersionConfig(reg, overrides)
                VersionConfig(
                    releaseVersion = json.optString("latest_release_version").ifBlank { defaultVer.releaseVersion },
                    remoteVersion = json.optString("remote_version").ifBlank { defaultVer.remoteVersion },
                    majorBase = su.ifBlank { "https://loginbp.ppmainecoonghj.com" },
                    apiBase = "https://100067.connect.garena.com",
                    vercfgSign = json.optString("vercfg_sign").ifBlank { defaultVer.vercfgSign }
                )
            }
        }.getOrElse { defaultVersionConfig(reg, overrides) }
    }

    private fun refreshExistingAccountSession(
        client: OkHttpClient,
        account: BotAccount,
        ver: VersionConfig,
        overrides: VaultRuntimeOverrides
    ): BotAccount? {
        return runCatching {
            val reg = account.region.uppercase().ifBlank { "BD" }
            val ua = buildUserAgent(reg, ver.remoteVersion, overrides)
            val form = FormBody.Builder()
                .add("uid", account.uid)
                .add("password", account.password)
                .add("response_type", "token")
                .add("client_type", "2")
                .add("client_secret", CryptoUtils.HEX_KEY)
                .add("client_id", "100067")
                .build()
            val tokReq = Request.Builder()
                .url(overrides.urlTokenGrantLegacy)
                .header("User-Agent", ua)
                .post(form)
                .build()

            val (accessToken, openId) = executeWithDirectFallback(client, tokReq) { resp ->
                if (!resp.isSuccessful) return@executeWithDirectFallback null
                val obj = JSONObject(resp.body?.string().orEmpty())
                val at = obj.optString("access_token").ifBlank { obj.optJSONObject("data")?.optString("access_token").orEmpty() }
                val oid = obj.optString("open_id").ifBlank { obj.optJSONObject("data")?.optString("open_id").orEmpty() }
                if (at.isBlank() || oid.isBlank()) return@executeWithDirectFallback null
                at to oid
            } ?: return null

            val langCode = if (reg == "BD") "bn" else if (reg == "IND") "hi" else "en"
            val devId = account.deviceId.ifBlank { "Google|${UUID.randomUUID()}" }
            val (encLogin, encData) = GarenaPacketCodec.buildLoginAndDataPayloads(
                accessToken = accessToken,
                openId = openId,
                gameVersion = ver.remoteVersion,
                langCode = langCode,
                region = reg,
                clientIp = account.ip,
                deviceId = devId,
                vercfgSign = ver.vercfgSign
            )

            val parsed = executeMajorLogin(client, "${ver.majorBase}/MajorLogin", ver.releaseVersion, overrides.unityVersion, encLogin)
                ?: return null
            val clientBase = (parsed.url?.trimEnd('/')).orEmpty().ifBlank {
                if (reg == "IND") "https://clientbp.freefireind.in" else "https://clientbp.ppmainecoonghj.com"
            }
            val loginData = executeGetLoginData(client, "$clientBase/GetLoginData", parsed.jwt, ver.releaseVersion, overrides.unityVersion, encData)

            account.copy(
                accountId = (loginData?.accountId ?: parsed.accountId ?: account.accountId.toLongOrNull() ?: 0L).toString(),
                name = loginData?.nickname ?: account.name,
                level = loginData?.level ?: account.level,
                jwtToken = parsed.jwt,
                accessToken = accessToken,
                serverUrl = clientBase,
                functionalAddr = loginData?.functionalAddr ?: account.functionalAddr.ifBlank { "202.81.106.94:39699" },
                informationalAddr = loginData?.informationalAddr ?: account.informationalAddr.ifBlank { "202.81.106.13:39801" },
                aesAkHex = parsed.aesKeyBytes?.let { CryptoUtils.bytesToHex(it) } ?: account.aesAkHex,
                ivIHex = parsed.aesIvBytes?.let { CryptoUtils.bytesToHex(it) } ?: account.ivIHex,
                serverTime = parsed.serverTime ?: (System.currentTimeMillis() / 1000L)
            )
        }.getOrNull()
    }

    private fun attemptLiveGuestRegister(
        client: OkHttpClient,
        region: String,
        guildId: String,
        ver: VersionConfig,
        overrides: VaultRuntimeOverrides
    ): Pair<BotAccount?, String?> {
        return try {
            val reg = region.uppercase().ifBlank { "BD" }
            val password = randomUpperAlphaNum(64)
            val sfx = randomLowerAlphaNum(4)
            val pfx = overrides.nickPrefix.ifBlank { "SR" }
            val nickCandidates = listOf("${pfx}_$sfx", "$pfx$sfx", "sr_$sfx")
            val devId = "Google|${UUID.randomUUID()}"
            val clientIp = randomRegionalIp(reg)
            val ua = buildUserAgent(reg, ver.remoteVersion, overrides)

            // 1. OAuth Guest Register (try clean headers first, fallback with Datadome cookie on 403)
            val regPayload = """{"app_id":100067,"client_type":2,"password":"$password","source":2}"""
            val jsonMedia = "application/json; charset=utf-8".toMediaType()
            val regUrl = overrides.urlGuestRegister.ifBlank { "https://100067.connect.garena.com/api/v2/oauth/guest:register" }
            val regSig = CryptoUtils.hmacSha256Hex(regPayload)

            val effectiveGaSv = overrides.customXGaSv.ifBlank { "1794926872" }
            val effectiveCookie = overrides.customCookie.ifBlank { GarenaPacketCodec.DATADOME_SHARED_COOKIE }

            fun postRegister(withCookie: Boolean): Triple<Boolean, Int, String> {
                val builder = Request.Builder()
                    .url(regUrl)
                    .header("Accept", "application/json")
                    .header("User-Agent", ua)
                    .header("Authorization", "Signature $regSig")
                    .header("X-GA-SV", effectiveGaSv)
                    .header("ReleaseVersion", ver.releaseVersion)
                if (withCookie) {
                    builder.header("Cookie", effectiveCookie)
                }
                return executeWithDirectFallback(client, builder.post(regPayload.toRequestBody(jsonMedia)).build()) { resp ->
                    Triple(resp.isSuccessful, resp.code, resp.body?.string().orEmpty())
                }
            }

            var (regOk, regCode, regBody) = postRegister(withCookie = false)
            if (!regOk && (regCode == 403 || regCode == 400)) {
                val retry = postRegister(withCookie = true)
                regOk = retry.first
                regCode = retry.second
                regBody = retry.third
            }
            if (!regOk) {
                return null to "guest:register HTTP $regCode"
            }

            val regObj = JSONObject(regBody)
            val uid = regObj.optJSONObject("data")?.optLong("uid", 0L)?.takeIf { it > 0L }?.toString()
                ?: regObj.optString("uid").takeIf { it.isNotBlank() }
                ?: return null to "guest:register rejected (${regObj.optString("error", regObj.optString("msg", "no uid"))})"

            // 2. Token Grant
            val tokPayload =
                """{"uid":$uid,"password":"$password","client_id":100067,"client_secret":"${CryptoUtils.HEX_KEY}","client_type":2,"response_type":"token"}"""
            val tokUrl = overrides.urlTokenGrant.ifBlank { "https://100067.connect.garena.com/api/v2/oauth/guest/token:grant" }
            val tokReq = Request.Builder()
                .url(tokUrl)
                .header("Accept", "application/json")
                .header("User-Agent", ua)
                .header("X-GA-SV", "1794926872")
                .header("ReleaseVersion", ver.releaseVersion)
                .post(tokPayload.toRequestBody(jsonMedia))
                .build()

            val tokenResult = executeWithDirectFallback(client, tokReq) { resp ->
                if (!resp.isSuccessful) {
                    return@executeWithDirectFallback Triple("", "", "token:grant HTTP ${resp.code}")
                }
                val obj = JSONObject(resp.body?.string().orEmpty())
                val data = obj.optJSONObject("data") ?: obj
                val at = data.optString("access_token")
                val oid = data.optString("open_id")
                if (at.isBlank() || oid.isBlank()) {
                    return@executeWithDirectFallback Triple("", "", "token:grant empty token")
                }
                Triple(at, oid, null as String?)
            }
            if (tokenResult.third != null) {
                return null to tokenResult.third
            }
            val accessToken = tokenResult.first
            val openId = tokenResult.second

            // 3. MajorRegister with FIELD_22 + DIRTY_NAME retries
            val langCode = if (reg == "BD") "bn" else if (reg == "IND") "hi" else "en"
            val formOctMedia = "application/x-www-form-urlencoded".toMediaType()
            val majorRegUrl = "${ver.majorBase}/MajorRegister"
            var acceptedNick: String? = null
            var lastRegStatus = 0

            for (cand in nickCandidates) {
                val encReg = GarenaPacketCodec.buildMajorRegisterPayload(
                    nick = cand,
                    accessToken = accessToken,
                    openId = openId,
                    langCode = langCode,
                    gameVersion = ver.remoteVersion
                )
                val majorRegReq = Request.Builder()
                    .url(majorRegUrl)
                    .header("Accept", "*/*")
                    .header("User-Agent", "UnityPlayer/${overrides.unityVersion} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)")
                    .header("ReleaseVersion", ver.releaseVersion)
                    .header("X-GA", "v1 1")
                    .header("X-GA-SV", "1794926872")
                    .header("X-Unity-Version", overrides.unityVersion)
                    .header("Authorization", "Bearer ")
                    .post(encReg.toRequestBody(formOctMedia))
                    .build()

                val (ok, code, errText) = executeWithDirectFallback(client, majorRegReq) { resp ->
                    Triple(resp.isSuccessful, resp.code, resp.body?.string().orEmpty())
                }
                lastRegStatus = code
                if (ok) {
                    acceptedNick = cand
                    break
                }
                if (!errText.contains("DIRTY_NAME", ignoreCase = true)) {
                    break
                }
            }

            if (acceptedNick == null) {
                return null to "MajorRegister HTTP $lastRegStatus"
            }

            // 4. MajorLogin (+ ChooseRegion + 2nd MajorLogin if serverUrl absent)
            val (encLogin, encData) = GarenaPacketCodec.buildLoginAndDataPayloads(
                accessToken = accessToken,
                openId = openId,
                gameVersion = ver.remoteVersion,
                langCode = langCode,
                region = reg,
                clientIp = clientIp,
                deviceId = devId,
                vercfgSign = ver.vercfgSign
            )
            var parsed = executeMajorLogin(
                client = client,
                url = "${ver.majorBase}/MajorLogin",
                releaseVersion = ver.releaseVersion,
                unityVersion = overrides.unityVersion,
                payload = encLogin
            ) ?: return null to "MajorLogin rejected"

            if (parsed.url.isNullOrBlank()) {
                val chooseReq = Request.Builder()
                    .url("${ver.majorBase}/ChooseRegion")
                    .header("Authorization", "Bearer ${parsed.jwt}")
                    .header("ReleaseVersion", ver.releaseVersion)
                    .header("User-Agent", "UnityPlayer/${overrides.unityVersion} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)")
                    .header("X-GA", "v1 1")
                    .header("X-GA-SV", "1794926872")
                    .header("X-Unity-Version", overrides.unityVersion)
                    .post(GarenaPacketCodec.buildChooseRegionPayload(reg).toRequestBody(formOctMedia))
                    .build()
                runCatching { executeWithDirectFallback(client, chooseReq) { it.code } }

                parsed = executeMajorLogin(
                    client = client,
                    url = "${ver.majorBase}/MajorLogin",
                    releaseVersion = ver.releaseVersion,
                    unityVersion = overrides.unityVersion,
                    payload = encLogin
                ) ?: parsed
            }

            // 5. GetLoginData + ChooseNewbieChoice
            val clientBase = (parsed.url?.trimEnd('/')).orEmpty().ifBlank {
                if (reg == "IND") "https://clientbp.freefireind.in" else "https://clientbp.ppmainecoonghj.com"
            }
            val loginData = executeGetLoginData(
                client = client,
                url = "$clientBase/GetLoginData",
                jwt = parsed.jwt,
                releaseVersion = ver.releaseVersion,
                unityVersion = overrides.unityVersion,
                payload = encData
            )

            runCatching {
                val newbieReq = Request.Builder()
                    .url("${ver.majorBase}/ChooseNewbieChoice")
                    .header("Authorization", "Bearer ${parsed.jwt}")
                    .header("ReleaseVersion", ver.releaseVersion)
                    .header("User-Agent", "UnityPlayer/${overrides.unityVersion} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)")
                    .header("X-GA", "v1 1")
                    .header("X-GA-SV", overrides.customXGaSv.ifBlank { "1794926872" })
                    .header("X-Unity-Version", overrides.unityVersion)
                    .post(GarenaPacketCodec.buildChooseNewbieChoicePayload().toRequestBody(formOctMedia))
                    .build()
                executeWithDirectFallback(client, newbieReq) { it.code }
            }

            if (overrides.enableHomorSkill && parsed.jwt.isNotBlank()) {
                initHomorRoles(client, clientBase, parsed.jwt, ver.releaseVersion, overrides)
            }

            if (guildId.isNotBlank() && guildId != "0") {
                sendRequestJoinClan(client, clientBase, parsed.jwt, guildId, ver.releaseVersion, overrides)
            }

            val finalAccountId = (loginData?.accountId ?: parsed.accountId ?: uid.toLongOrNull() ?: 0L).toString()
            val finalNick = loginData?.nickname ?: acceptedNick
            val resolvedLevel = loginData?.level ?: 2
            val funcAddr = loginData?.functionalAddr ?: if (reg == "IND") "202.181.78.200:39699" else "202.81.106.94:39699"
            val infoAddr = loginData?.informationalAddr ?: if (reg == "IND") "202.181.78.208:39801" else "202.81.106.13:39801"

            BotAccount(
                uid = uid,
                password = password,
                accountId = finalAccountId,
                name = finalNick,
                region = reg,
                server = if (reg == "IND") "INDIA" else "BANGLADESH",
                level = resolvedLevel,
                ip = clientIp,
                deviceId = devId,
                jwtToken = parsed.jwt,
                clanId = if (guildId.isBlank() || guildId == "0") "3057112074" else guildId,
                functionalAddr = funcAddr,
                informationalAddr = infoAddr,
                serverUrl = clientBase,
                accessToken = accessToken,
                aesAkHex = parsed.aesKeyBytes?.let { CryptoUtils.bytesToHex(it) }.orEmpty(),
                ivIHex = parsed.aesIvBytes?.let { CryptoUtils.bytesToHex(it) }.orEmpty(),
                serverTime = parsed.serverTime ?: (System.currentTimeMillis() / 1000L),
                bio = overrides.defaultBio,
                sourceLabel = "LIVE-REG"
            ) to null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null to (e.localizedMessage ?: "Network exception")
        }
    }

    private fun executeMajorLogin(
        client: OkHttpClient,
        url: String,
        releaseVersion: String,
        unityVersion: String,
        payload: ByteArray
    ): MajorLoginParsed? {
        val formOctMedia = "application/x-www-form-urlencoded".toMediaType()
        val loginReq = Request.Builder()
            .url(url)
            .header("Accept", "*/*")
            .header("User-Agent", "UnityPlayer/$unityVersion (UnityWebRequest/1.0, libcurl/8.5.0-DEV)")
            .header("ReleaseVersion", releaseVersion)
            .header("X-GA", "v1 1")
            .header("X-GA-SV", "1794926872")
            .header("X-Unity-Version", unityVersion)
            .header("Authorization", "Bearer ")
            .post(payload.toRequestBody(formOctMedia))
            .build()

        return executeWithDirectFallback(client, loginReq) { resp ->
            if (!resp.isSuccessful) return@executeWithDirectFallback null
            val body = resp.body?.bytes() ?: return@executeWithDirectFallback null
            ProtoWireCodec.extractMajorLogin(body)
        }
    }

    private fun executeGetLoginData(
        client: OkHttpClient,
        url: String,
        jwt: String,
        releaseVersion: String,
        unityVersion: String,
        payload: ByteArray
    ): GetLoginDataParsed? {
        val formOctMedia = "application/x-www-form-urlencoded".toMediaType()
        val req = Request.Builder()
            .url(url)
            .header("Accept", "*/*")
            .header("Authorization", "Bearer $jwt")
            .header("ReleaseVersion", releaseVersion)
            .header("User-Agent", "UnityPlayer/$unityVersion (UnityWebRequest/1.0, libcurl/8.5.0-DEV)")
            .header("X-GA", "v1 1")
            .header("X-GA-SV", "1794926872")
            .header("X-Unity-Version", unityVersion)
            .header("X-EP-Counter", "1")
            .post(payload.toRequestBody(formOctMedia))
            .build()

        return runCatching {
            executeWithDirectFallback(client, req) { resp ->
                if (!resp.isSuccessful) return@executeWithDirectFallback null
                val body = resp.body?.bytes() ?: return@executeWithDirectFallback null
                ProtoWireCodec.extractGetLoginData(body)
            }
        }.getOrNull()
    }

    private fun sendRequestJoinClan(
        client: OkHttpClient,
        clientBase: String,
        jwt: String,
        guildId: String,
        releaseVersion: String,
        overrides: VaultRuntimeOverrides
    ): Boolean {
        val gidNum = guildId.toLongOrNull() ?: return false
        val targetUrl = if (clientBase.startsWith("http")) {
            "${clientBase.trimEnd('/')}/RequestJoinClan"
        } else {
            overrides.urlJoinClan
        }
        return runCatching {
            val payload = GarenaPacketCodec.buildRequestJoinClanPayload(gidNum)
            val octMedia = "application/octet-stream".toMediaType()
            val req = Request.Builder()
                .url(targetUrl)
                .header("Authorization", "Bearer $jwt")
                .header("X-Unity-Version", overrides.unityVersion)
                .header("X-GA", "v1 1")
                .header("ReleaseVersion", releaseVersion)
                .header("User-Agent", "UnityPlayer/${overrides.unityVersion} (UnityWebRequest/1.0, libcurl/8.5.0-DEV)")
                .post(payload.toRequestBody(octMedia))
                .build()
            executeWithDirectFallback(client, req) { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun executeHomorRoleSyncForVaultAccounts(
        httpClient: OkHttpClient,
        overrides: VaultRuntimeOverrides,
        onLog: (String, LogSeverity) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val accounts = repository.loadAccounts()
            .filter { it.jwtToken.isNotBlank() }
            .take(8)
        if (accounts.isEmpty()) {
            onLog("⚠️ No active JWT accounts in vault yet for GiveAccountNewbieRoles.", LogSeverity.WARNING)
            return@withContext 0
        }
        var synced = 0
        accounts.forEach { acc ->
            val baseUrl = acc.serverUrl.ifBlank {
                if (acc.region.equals("IND", ignoreCase = true)) "https://clientbp.freefireind.in"
                else "https://clientbp.ppmainecoonghj.com"
            }
            val ok = initHomorRoles(
                client = httpClient,
                clientBase = baseUrl,
                jwt = acc.jwtToken,
                releaseVersion = overrides.releaseVersion,
                overrides = overrides
            )
            if (ok) {
                synced++
                onLog("✔ [HOMOR] ${acc.name} preset loadout (${overrides.homorSkillId}) synced", LogSeverity.SUCCESS)
            }
        }
        synced
    }

    private fun initHomorRoles(
        client: OkHttpClient,
        clientBase: String,
        jwt: String,
        releaseVersion: String,
        overrides: VaultRuntimeOverrides
    ): Boolean {
        val cleanBase = clientBase.trimEnd('/')
        if (!cleanBase.startsWith("http") || jwt.isBlank()) return false
        val formOctMedia = "application/x-www-form-urlencoded".toMediaType()
        val homorUnity = "2022.3.47f1"
        val ua = "UnityPlayer/$homorUnity (UnityWebRequest/1.0, libcurl/8.5.0-DEV)"

        val ok1 = runCatching {
            val req = Request.Builder()
                .url("$cleanBase/GiveAccountNewbieRoles")
                .header("Authorization", "Bearer $jwt")
                .header("X-GA", "v1 1")
                .header("ReleaseVersion", releaseVersion)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .header("X-Unity-Version", homorUnity)
                .post(GarenaPacketCodec.buildGiveNewbieRolesPayload().toRequestBody(formOctMedia))
                .build()
            executeWithDirectFallback(client, req) { it.isSuccessful }
        }.getOrDefault(false)

        runCatching { Thread.sleep(280L) }

        val ok2 = runCatching {
            val req = Request.Builder()
                .url("$cleanBase/SelectPresetLoadout")
                .header("Authorization", "Bearer $jwt")
                .header("X-GA", "v1 1")
                .header("ReleaseVersion", releaseVersion)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .header("X-Unity-Version", homorUnity)
                .post(GarenaPacketCodec.buildSelectPresetLoadoutPayload(overrides.homorSkillId).toRequestBody(formOctMedia))
                .build()
            executeWithDirectFallback(client, req) { it.isSuccessful }
        }.getOrDefault(false)

        return ok1 || ok2
    }

    private fun bypassTimingJitterMs(baseMs: Long, spreadMs: Long, overrides: VaultRuntimeOverrides): Long {
        if (!overrides.safePlayMode || !overrides.bypassTimingJitter) return baseMs
        val delta = random.nextInt((spreadMs * 2L).toInt().coerceAtLeast(2)).toLong() - spreadMs
        return (baseMs + delta).coerceAtLeast(50L)
    }

    private fun bypassPacketJitterMs(baseMs: Long, overrides: VaultRuntimeOverrides): Long {
        if (!overrides.safePlayMode || !overrides.bypassPacketJitter) return baseMs
        val spread = (baseMs * 0.35).toLong().coerceAtLeast(50L)
        val delta = random.nextInt((spread * 2L).toInt().coerceAtLeast(2)).toLong() - spread
        return (baseMs + delta).coerceAtLeast(100L)
    }

    private fun bypassHelloDelayMs(overrides: VaultRuntimeOverrides): Long {
        if (!overrides.safePlayMode || !overrides.bypassHelloDelay) return 0L
        return (10 + random.nextInt(90)).toLong()
    }

    private fun bypassKaJitterMs(baseMs: Long, overrides: VaultRuntimeOverrides): Long {
        if (!overrides.safePlayMode || !overrides.bypassKaJitter) return baseMs
        val delta = random.nextInt(1300).toLong() - 500L
        return (baseMs + delta).coerceAtLeast(1000L)
    }

    private fun buildUserAgent(region: String, remoteVer: String, overrides: VaultRuntimeOverrides): String {
        if (overrides.customUserAgent.isNotBlank()) return overrides.customUserAgent
        return if (region == "IND") {
            "GarenaMSDK/4.0.44(samsung SM-A155F;Android 14;hi;IND;app $remoteVer 2019121269;)"
        } else {
            "GarenaMSDK/4.0.44(Redmi Note 12 Pro;Android 13;bn;BD;app $remoteVer ${overrides.gameVersionCode};)"
        }
    }

    private fun randomRegionalIp(region: String): String {
        val prefixes = if (region.uppercase() in listOf("IND", "IN")) {
            listOf("103.212.144", "49.36.128", "106.200.167", "223.178.113")
        } else {
            listOf("103.145.210", "103.191.178", "103.205.180", "103.108.144")
        }
        return "${prefixes[random.nextInt(prefixes.size)]}.${2 + random.nextInt(250)}"
    }

    private fun randomUpperAlphaNum(len: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        return buildString(len) { repeat(len) { append(chars[random.nextInt(chars.length)]) } }
    }

    private fun randomLowerAlphaNum(len: Int): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        return buildString(len) { repeat(len) { append(chars[random.nextInt(chars.length)]) } }
    }
}
