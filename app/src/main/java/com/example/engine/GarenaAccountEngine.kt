package com.example.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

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
    private val utcOffsetMs = AtomicLong(0L)
    @Volatile private var utcSynced = false

    private data class VersionConfig(
        val releaseVersion: String,
        val remoteVersion: String,
        val majorBase: String,
        val apiBase: String,
        val vercfgSign: String
    )

    private data class MajorLoginOutcome(
        val parsed: MajorLoginParsed? = null,
        val banReason: String? = null,
        val httpCode: Int = 0
    )

    private data class RegisteredGuestOutcome(
        val account: BotAccount,
        val bioOk: Boolean,
        val bannerOk: Boolean,
        val homorOk: Boolean
    )

    private enum class DirectClanJoinResult {
        JOINED,
        ALREADY_IN,
        BANNED,
        FAILED
    }

    private enum class ExternalClanApiResult {
        JOINED,
        DEAD_ENDPOINT,
        FAILED
    }

    fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Generates live Free Fire guest accounts in strict two-step order:
     * 1) Register + fill Bio/Banner/Homor and save all accounts to encrypted vault
     * 2) Auto-join guild via ariyan-join API -> /RequestJoinClan fallback with clan_state dedup
     */
    suspend fun generateStandaloneBatch(
        region: String,
        requestedCount: Int,
        guildId: String,
        overrides: VaultRuntimeOverrides = VaultScriptRuntime.parseVaultOverrides(provisioner),
        onLog: (String, LogSeverity) -> Unit
    ): List<BotAccount> = withContext(Dispatchers.IO) {
        val reg = region.uppercase().ifBlank { "BD" }
        val count = requestedCount.coerceIn(1, 25)
        val effectiveGuild = when {
            guildId == "0" -> "0"
            guildId.isNotBlank() -> guildId
            else -> overrides.clanIdOverride
        }
        val hasNet = isNetworkAvailable()
        if (!hasNet) {
            onLog("✖ Network offline — live guest generation requires internet connectivity.", LogSeverity.ERROR)
            return@withContext emptyList()
        }

        val httpClient = proxyManager.buildDirectHttpClient()
        onLog("🌐 Syncing Garena version metadata ($reg) via Direct TLS...", LogSeverity.INFO)
        val ver = fetchVersionConfig(httpClient, reg, overrides)
        onLog(
            "✔ Version Locked: ${ver.releaseVersion} | Client: ${ver.remoteVersion} | SafePlay: ${if (overrides.safePlayMode) "ON" else "OFF"}",
            LogSeverity.SUCCESS
        )
        onLog("═══ PHASE 1: GENERATE & FILL GUEST ACCOUNTS (BIO / BANNER / HOMOR) ═══", LogSeverity.ACCENT)

        val created = mutableListOf<BotAccount>()
        var rlRounds = 0
        var fails = 0
        var slot = 1
        while (slot <= count && currentCoroutineContext().isActive) {
            onLog("⌛ [Account $slot/$count] Registering + filling live $reg guest...", LogSeverity.INFO)
            val (regOutcome, err) = attemptLiveGuestRegister(httpClient, reg, effectiveGuild, ver, overrides)
            if (regOutcome != null) {
                rlRounds = 0
                fails = 0
                val acc = regOutcome.account
                created += acc
                // Match main.py _mini_save_json_only: save accounts.json + diverse devices.json (not premature token_cache)
                repository.upsertAccount(acc)
                val adDevId = deterministicAdDeviceId(acc.uid)
                val diverseProfile = WorkspaceDataRepository.pickDiverseDeviceSpec(
                    seedKey = acc.uid,
                    deviceId = adDevId,
                    clientIp = acc.ip,
                    preferredModel = if (reg == "IND") "SM-A155F" else "HONOR LGN-LX2"
                )
                repository.saveDeviceEntry(acc.uid, diverseProfile)
                val bTag = if (regOutcome.bioOk) "BIO:OK" else "BIO:NO"
                val bnTag = if (regOutcome.bannerOk) "BAN:OK" else "BAN:NO"
                val hmTag = if (regOutcome.homorOk) "HMR:OK" else "HMR:NO"
                onLog(
                    "✔ [$slot/$count] ${acc.name} | UID:${acc.uid} | LV.${acc.level} | $bTag $bnTag $hmTag",
                    LogSeverity.SUCCESS
                )
                slot++
                delay(bypassTimingJitterMs(500L, 180L, overrides))
            } else if (err == "RATE_LIMIT") {
                rlRounds++
                if (rlRounds > 4) {
                    onLog("✖ Aborted: Garena rate-limit exceeded after $rlRounds backoff cycles.", LogSeverity.ERROR)
                    break
                }
                val waitSec = minOf(15 * rlRounds, 45)
                onLog("⏳ Rate-limited (429/503) — cooling down ${waitSec}s (anti-ban protection)...", LogSeverity.WARNING)
                delay(waitSec * 1000L)
            } else if (err?.startsWith("BANNED:") == true) {
                onLog("✖ Stopped immediately: $err", LogSeverity.ERROR)
                break
            } else {
                fails++
                onLog("✖ [$slot/$count] Failed: ${err ?: "Unknown error"}", LogSeverity.ERROR)
                if (fails >= 6) {
                    onLog("✖ Too many consecutive registration failures ($fails); stopping cleanly.", LogSeverity.ERROR)
                    break
                }
                slot++
                delay(bypassTimingJitterMs(650L, 250L, overrides))
            }
        }

        val finalAccounts = if (created.isNotEmpty() && effectiveGuild.isNotBlank() && effectiveGuild != "0") {
            autoJoinGuildBatch(
                httpClient = httpClient,
                accounts = created,
                guildId = effectiveGuild,
                ver = ver,
                overrides = overrides,
                refreshExternalSessions = true,
                onLog = onLog
            )
        } else {
            created
        }

        onLog("🎉 Guest Generator complete: ${finalAccounts.size}/$count live account(s) saved encrypted.", LogSeverity.SUCCESS)
        finalAccounts
    }

    suspend fun runAutomationSession(
        region: String,
        requestedCount: Int,
        guildId: String,
        useExistingOnly: Boolean,
        autoFallback: Boolean,
        overrides: VaultRuntimeOverrides = VaultScriptRuntime.parseVaultOverrides(provisioner),
        onLog: (String, LogSeverity) -> Unit,
        onSquadsUpdated: (List<ActiveSquadInfo>) -> Unit,
        onGloryEarned: (Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        val rawReg = region.uppercase().ifBlank { "IND" }
        val reg = if (rawReg == "IN") "IND" else rawReg
        val count = requestedCount.coerceIn(1, 25)
        val effectiveGuild = when {
            guildId == "0" -> "0"
            guildId.isNotBlank() -> guildId
            else -> overrides.clanIdOverride
        }
        val hasNet = isNetworkAvailable()
        if (!hasNet) {
            onLog("⚠️ No internet connection — offline mode", LogSeverity.WARNING)
        }

        val httpClient = proxyManager.buildDirectHttpClient()
        val ver = if (hasNet) {
            onLog("🌐 Syncing live Garena version ($reg) via Direct TLS...", LogSeverity.INFO)
            fetchVersionConfig(httpClient, reg, overrides)
        } else {
            defaultVersionConfig(reg, overrides)
        }
        onLog(
            "✔ Version Locked: ${ver.releaseVersion} | Client: ${ver.remoteVersion} | SafePlay: ${if (overrides.safePlayMode) "ON" else "OFF"}",
            LogSeverity.SUCCESS
        )

        val existingPool = repository.loadAccounts()
        val regionMatchedPool = existingPool.filter { it.region.equals(reg, ignoreCase = true) }
            .ifEmpty { existingPool }

        val preparedAccounts = mutableListOf<BotAccount>()

        if (useExistingOnly) {
            val loaded = existingPool.take(count)
            if (loaded.isEmpty()) {
                onLog("✖ accounts.json is empty. Upload accounts.json in Admin Vault or choose Create New.", LogSeverity.ERROR)
                return@withContext
            }
            onLog("═══ PHASE 1: VERIFY & SETUP EXISTING ACCOUNTS (${loaded.size}) ═══", LogSeverity.ACCENT)
            loaded.forEachIndexed { index, rawAcc ->
                if (!currentCoroutineContext().isActive) return@withContext
                var updated = rawAcc.copy(sourceLabel = "ACCOUNTS.JSON")
                val needsRefresh = updated.jwtToken.isBlank() ||
                    updated.accessToken.isBlank() ||
                    updated.aesAkHex.isBlank() ||
                    isJwtExpiredOrNearExpiry(updated.jwtToken)
                if (hasNet && needsRefresh) {
                    val (refreshed, banMsg) = refreshExistingAccountSession(httpClient, updated, ver, overrides)
                    if (banMsg != null) {
                        onLog("🚫 [${index + 1}/${loaded.size}] Skipping banned account ${updated.name}: $banMsg", LogSeverity.ERROR)
                        return@forEachIndexed
                    }
                    if (refreshed != null) {
                        updated = refreshed
                        repository.upsertAccount(refreshed)
                        repository.saveTokenCacheEntry(refreshed)
                    }
                }
                if (hasNet && updated.jwtToken.isNotBlank() && overrides.enableHomorSkill) {
                    val baseUrl = resolveClanUrlForRegion(extractRegionFromJwt(updated.jwtToken) ?: updated.region)
                    initHomorRoles(httpClient, updated.serverUrl.ifBlank { baseUrl }, updated.jwtToken, ver.releaseVersion, overrides)
                }
                preparedAccounts += updated
                onLog(
                    "  [✔ ${index + 1}/${loaded.size}] ${updated.name} | UID:${updated.uid} | ${updated.region} | GW:${updated.functionalAddr}",
                    LogSeverity.SUCCESS
                )
                delay(bypassTimingJitterMs(150L, 60L, overrides))
            }
        } else {
            onLog("═══ PHASE 1: GENERATE & FILL GUEST ACCOUNTS (BIO / BANNER / HOMOR) ═══", LogSeverity.ACCENT)
            var liveCreatedCount = 0
            var recoveredCount = 0
            var rlRounds = 0
            var banAborted = false
            var slot = 1

            while (slot <= count && currentCoroutineContext().isActive && !banAborted) {
                onLog("⌛ [$slot/$count] Registering + filling live Garena guest...", LogSeverity.INFO)

                var account: BotAccount? = null
                var failReason = "Gateway timeout"
                if (hasNet) {
                    val (regOutcome, err) = attemptLiveGuestRegister(httpClient, reg, effectiveGuild, ver, overrides, onLog)
                    if (err != null) failReason = err

                    if (err == "RATE_LIMIT") {
                        rlRounds++
                        if (rlRounds > 4) {
                            onLog("✖ Aborted: Garena rate-limit exceeded after $rlRounds backoff cycles.", LogSeverity.ERROR)
                            break
                        }
                        val waitSec = minOf(15 * rlRounds, 45)
                        onLog("⏳ Rate-limited (429/503) — cooling down ${waitSec}s...", LogSeverity.WARNING)
                        delay(waitSec * 1000L)
                        continue
                    }

                    if (err?.startsWith("BANNED:") == true) {
                        banAborted = true
                        onLog("🚫 $err — halting registration to protect IP/device!", LogSeverity.ERROR)
                    }

                    if (regOutcome != null) {
                        rlRounds = 0
                        liveCreatedCount++
                        account = regOutcome.account
                        repository.upsertAccount(account)
                        val adDevId = deterministicAdDeviceId(account.uid)
                        val diverseProfile = WorkspaceDataRepository.pickDiverseDeviceSpec(
                            seedKey = account.uid,
                            deviceId = adDevId,
                            clientIp = account.ip,
                            preferredModel = if (reg == "IND") "SM-A155F" else "HONOR LGN-LX2"
                        )
                        repository.saveDeviceEntry(account.uid, diverseProfile)
                        val bTag = if (regOutcome.bioOk) "BIO:OK" else "BIO:NO"
                        val bnTag = if (regOutcome.bannerOk) "BAN:OK" else "BAN:NO"
                        val hmTag = if (regOutcome.homorOk) "HMR:OK" else "HMR:NO"
                        onLog(
                            "✔ [$slot/$count] LIVE: ${account.name} | UID:${account.uid} | LV.${account.level} | $bTag $bnTag $hmTag",
                            LogSeverity.SUCCESS
                        )
                    }
                } else {
                    failReason = "Offline network"
                }

                if (account == null && !banAborted) {
                    val poolCandidate = regionMatchedPool.getOrNull(slot - 1)
                        ?: existingPool.getOrNull((slot - 1) % existingPool.size.coerceAtLeast(1))
                    if (autoFallback && poolCandidate != null) {
                        recoveredCount++
                        var activated = poolCandidate.copy(sourceLabel = "POOL-VERIFIED")
                        if (hasNet && (activated.jwtToken.isBlank() || activated.aesAkHex.isBlank() || isJwtExpiredOrNearExpiry(activated.jwtToken))) {
                            val (refreshed, banMsg) = refreshExistingAccountSession(httpClient, activated, ver, overrides)
                            if (banMsg == null && refreshed != null) {
                                activated = refreshed
                                repository.upsertAccount(activated)
                                repository.saveTokenCacheEntry(activated)
                            }
                        }
                        account = activated
                        onLog(
                            "⚠ [$slot/$count] Live reg ($failReason) -> verified pool ${activated.name} (${activated.uid})",
                            LogSeverity.WARNING
                        )
                    } else {
                        onLog("✖ [$slot/$count] Live registration failed: $failReason", LogSeverity.ERROR)
                    }
                }

                if (account != null) {
                    preparedAccounts += account
                }
                slot++
                if (!banAborted) {
                    delay(bypassTimingJitterMs(500L, 180L, overrides))
                }
            }

            onLog(
                "✔ Phase 1 complete: ${preparedAccounts.size}/$count accounts saved ($liveCreatedCount live, $recoveredCount verified pool)",
                LogSeverity.SUCCESS
            )
        }

        if (preparedAccounts.isEmpty()) {
            onLog("✖ Could not initialize bots. Verify internet connectivity or enable Auto-Fallback.", LogSeverity.ERROR)
            return@withContext
        }

        // Phase 2: Staged Guild Auto-Join with clan_state.json deduplication (NEVER inside registration loop!)
        val activeAccounts = if (hasNet && effectiveGuild.isNotBlank() && effectiveGuild != "0") {
            autoJoinGuildBatch(
                httpClient = httpClient,
                accounts = preparedAccounts,
                guildId = effectiveGuild,
                ver = ver,
                overrides = overrides,
                refreshExternalSessions = true,
                onLog = onLog
            )
        } else {
            preparedAccounts
        }

        onLog("═══ PHASE 3: SQUAD BOOT (${activeAccounts.size} BOTS -> ${(activeAccounts.size + 3) / 4} SQUAD) ═══", LogSeverity.ACCENT)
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

    /**
     * SafePlay / Anti-Ban Phase 2 Guild Auto-Join aligned 1:1 with main.py:
     * 1) Checks clan_state.json first to NEVER re-send join requests for already-joined accounts.
     * 2) Waits SafePlay stabilization delay so brand-new guest accounts are not flagged for 0ms guild spam.
     * 3) Calls _MINI_CLAN_JOIN_API (ariyan-join) FIRST when configured (matching main.py lines 4287-4366),
     *    collecting failed UIDs for /RequestJoinClan fallback (br_engine.py).
     * 4) Falls back to Direct /RequestJoinClan ONLY for failed UIDs or when ariyan-join is unconfigured,
     *    and only refreshes session cleanly if local JWT is missing/expired (avoiding dual-login ban).
     */
    private suspend fun autoJoinGuildBatch(
        httpClient: OkHttpClient,
        accounts: List<BotAccount>,
        guildId: String,
        ver: VersionConfig,
        overrides: VaultRuntimeOverrides,
        refreshExternalSessions: Boolean,
        onLog: (String, LogSeverity) -> Unit
    ): List<BotAccount> {
        onLog("═══ PHASE 2: GUILD AUTO-JOIN ($guildId • SAFEPLAY ANTI-BAN) ═══", LogSeverity.ACCENT)
        val alreadyJoinedSet = repository.loadJoinedClanUids().toMutableSet()
        val updatedList = MutableList(accounts.size) { accounts[it] }
        var joinedNow = 0
        var skippedDedup = 0
        var banHalted = false

        // Anti-ban cooldown after registration/setup before sending guild join packets
        val preJoinPauseMs = if (overrides.safePlayMode) {
            bypassTimingJitterMs(2400L, 600L, overrides)
        } else {
            600L
        }
        onLog("🛡️ [SafePlay] Stabilizing session (${preJoinPauseMs}ms) before guild join...", LogSeverity.INFO)
        delay(preJoinPauseMs)

        var joinApiDeadForBatch = false

        for ((idx, rawAcc) in accounts.withIndex()) {
            if (!currentCoroutineContext().isActive || banHalted) break
            val alreadyMarked = rawAcc.uid in alreadyJoinedSet ||
                (rawAcc.accountId.isNotBlank() && rawAcc.accountId in alreadyJoinedSet)
            if (alreadyMarked) {
                skippedDedup++
                val syncedAcc = if (rawAcc.clanId == guildId) rawAcc else rawAcc.copy(clanId = guildId)
                updatedList[idx] = syncedAcc
                onLog("  [CLAN SKIP] ${rawAcc.name} (${rawAcc.uid}) already joined (clan_state.json)", LogSeverity.INFO)
                continue
            }

            var joined = false
            // Step A (main.py:4296): Try _MINI_CLAN_JOIN_API (ariyan-join) first when configured & live
            if (overrides.clanJoinApiUrl.isNotBlank() && !joinApiDeadForBatch) {
                when (joinClanViaFallbackApi(httpClient, rawAcc.uid, rawAcc.password, guildId, rawAcc.region, overrides)) {
                    ExternalClanApiResult.JOINED -> {
                        joined = true
                        joinedNow++
                        var withClan = rawAcc.copy(clanId = guildId)
                        if (refreshExternalSessions && (withClan.jwtToken.isBlank() || withClan.aesAkHex.isBlank() || isJwtExpiredOrNearExpiry(withClan.jwtToken))) {
                            delay(bypassTimingJitterMs(2200L, 500L, overrides))
                            val (refreshed, banMsg) = refreshExistingAccountSession(httpClient, withClan, ver, overrides)
                            if (banMsg != null) {
                                onLog("🚫 [${withClan.name}] Post-join session check warning: $banMsg", LogSeverity.WARNING)
                            } else if (refreshed != null) {
                                withClan = refreshed.copy(clanId = guildId)
                            }
                        }
                        updatedList[idx] = withClan
                        repository.markClanJoined(rawAcc.uid, rawAcc.accountId)
                        repository.upsertAccount(withClan)
                        alreadyJoinedSet += rawAcc.uid
                        onLog("  [✔ CLAN API] Joined $guildId: ${rawAcc.name} (${rawAcc.uid})", LogSeverity.SUCCESS)
                    }
                    ExternalClanApiResult.DEAD_ENDPOINT -> {
                        joinApiDeadForBatch = true
                        onLog("  ↻ [CLAN API] External join endpoint offline (HTTP 404) — switching to Direct /RequestJoinClan...", LogSeverity.INFO)
                    }
                    ExternalClanApiResult.FAILED -> Unit
                }
            }

            // Step B (main.py:4363 / br_engine.py:2955): Direct /RequestJoinClan fallback for failed UIDs
            if (!joined && !banHalted && rawAcc.jwtToken.isNotBlank()) {
                if (overrides.clanJoinApiUrl.isNotBlank() && !joinApiDeadForBatch) {
                    delay(bypassTimingJitterMs(1200L, 350L, overrides))
                }
                val directResult = sendRequestJoinClan(
                    client = httpClient,
                    jwt = rawAcc.jwtToken,
                    fallbackRegion = rawAcc.region,
                    guildId = guildId,
                    releaseVersion = ver.releaseVersion,
                    overrides = overrides,
                    serverUrl = rawAcc.serverUrl
                )
                when (directResult) {
                    DirectClanJoinResult.JOINED, DirectClanJoinResult.ALREADY_IN -> {
                        joined = true
                        joinedNow++
                        val withClan = rawAcc.copy(clanId = guildId)
                        updatedList[idx] = withClan
                        repository.markClanJoined(rawAcc.uid, rawAcc.accountId)
                        repository.upsertAccount(withClan)
                        alreadyJoinedSet += rawAcc.uid
                        val tag = if (directResult == DirectClanJoinResult.ALREADY_IN) "ALREADY IN" else "DIRECT"
                        onLog("  [✔ CLAN $tag] $guildId: ${rawAcc.name} (${rawAcc.uid})", LogSeverity.SUCCESS)
                    }
                    DirectClanJoinResult.BANNED -> {
                        banHalted = true
                        onLog(
                            "🚫 [CLAN BAN-GUARD] Server flagged ${rawAcc.name} (${rawAcc.uid}) during guild join — halting remaining joins!",
                            LogSeverity.ERROR
                        )
                    }
                    DirectClanJoinResult.FAILED -> Unit
                }
            }

            if (!joined && !banHalted) {
                onLog("  [⚠ CLAN] Join pending/deferred for ${rawAcc.name} (${rawAcc.uid})", LogSeverity.WARNING)
            }
            if (!banHalted && idx < accounts.lastIndex) {
                val perAccountGap = if (overrides.safePlayMode) {
                    bypassTimingJitterMs(1600L, 450L, overrides)
                } else {
                    650L
                }
                delay(perAccountGap)
            }
        }

        onLog(
            "✔ Guild Join Summary ($guildId): +$joinedNow joined, $skippedDedup skipped (already in clan_state)",
            LogSeverity.SUCCESS
        )
        return updatedList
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

    private fun BotAccount.aesKeyBytes(): ByteArray =
        aesAkHex.takeIf { it.length == 32 }?.let { CryptoUtils.hexToBytes(it) } ?: CryptoUtils.AES_KEY

    private fun BotAccount.aesIvBytes(): ByteArray =
        ivIHex.takeIf { it.length == 32 }?.let { CryptoUtils.hexToBytes(it) } ?: CryptoUtils.AES_IV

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
        var cycle = 1

        while (currentCoroutineContext().isActive) {
            var connectedSockets = 0
            val activeSockets = mutableListOf<Pair<BotAccount, Socket>>()
            val infoSockets = mutableListOf<Socket>()

            if (hasNet) {
                for (bot in members) {
                    if (!currentCoroutineContext().isActive) break
                    val sock = connectAndHandshakeGateway(bot, region, "OnLine")
                    if (sock != null) {
                        connectedSockets++
                        activeSockets += bot to sock
                        connectInformationalGateway(bot, region)?.let { infoSockets += it }
                    }
                }
            }

            if (activeSockets.isNotEmpty()) {
                val (leaderAccount, leaderSocket) = activeSockets.first()
                val leaderId = leaderAccount.accountId.toLongOrNull() ?: leaderAccount.uid.toLongOrNull() ?: 0L
                val leaderKey = leaderAccount.aesKeyBytes()
                val leaderIv = leaderAccount.aesIvBytes()

                updateSquad { it.copy(status = "TCP LIVE ($connectedSockets/${members.size})") }
                onLog(
                    "🛰️ Squad #$squadNum [${leader.name}] TCP Online ($connectedSockets/${members.size}) -> $endpoint",
                    LogSeverity.SUCCESS
                )

                try {
                    val helloJitter = bypassHelloDelayMs(overrides)
                    if (helloJitter > 0L) delay(helloJitter)

                    val leaderOut = leaderSocket.getOutputStream()
                    var useTeamSearch = false
                    if (activeSockets.size > 1) {
                        leaderOut.write(
                            GarenaPacketCodec.createTeamPacket(
                                gameVersion = ver.remoteVersion,
                                region = region,
                                key = leaderKey,
                                iv = leaderIv
                            )
                        )
                        leaderOut.flush()
                        delay(bypassTimingJitterMs(750L, 250L, overrides))

                        for ((peerBot, _) in activeSockets.drop(1)) {
                            val pid = peerBot.accountId.toLongOrNull() ?: peerBot.uid.toLongOrNull() ?: continue
                            leaderOut.write(GarenaPacketCodec.invitePlayerPacket(pid, region, leaderKey, leaderIv))
                            leaderOut.flush()
                            delay(bypassTimingJitterMs(200L, 80L, overrides))
                        }

                        // Wait on peer TCP streams for server-assigned group_id from incoming 05.. invite frame
                        var confirmedPeers = 0
                        val peerScratches = Array(activeSockets.size) { ByteArrayOutputStream() }
                        val peerJoined = BooleanArray(activeSockets.size)
                        val inviteDeadline = System.currentTimeMillis() + 4500L
                        while (currentCoroutineContext().isActive && System.currentTimeMillis() < inviteDeadline && confirmedPeers < activeSockets.size - 1) {
                            for (i in 1 until activeSockets.size) {
                                if (peerJoined[i]) continue
                                val (peerBot, peerSock) = activeSockets[i]
                                runCatching {
                                    peerSock.soTimeout = 350
                                    val frame = GarenaPacketCodec.readNextGatewayFrame(peerSock.getInputStream(), peerScratches[i])
                                    if (frame.isNotEmpty()) {
                                        val pKey = peerBot.aesKeyBytes()
                                        val pIv = peerBot.aesIvBytes()
                                        val invite = GarenaPacketCodec.parseTeamInviteFrame(frame, pKey, pIv)
                                        val realGroupId = invite?.groupId
                                        if (!realGroupId.isNullOrBlank()) {
                                            val inviter = invite.inviterUid ?: leaderId
                                            val pid = peerBot.accountId.toLongOrNull() ?: peerBot.uid.toLongOrNull() ?: 0L
                                            val pout = peerSock.getOutputStream()
                                            pout.write(
                                                GarenaPacketCodec.acceptTeamInvitePacket(
                                                    leaderAccountId = inviter,
                                                    groupId = realGroupId,
                                                    region = region,
                                                    gameVersion = ver.remoteVersion,
                                                    key = pKey,
                                                    iv = pIv
                                                )
                                            )
                                            pout.flush()
                                            delay(220L)
                                            pout.write(GarenaPacketCodec.readyForGamePacket(pid, region, pKey, pIv))
                                            pout.flush()
                                            peerJoined[i] = true
                                            confirmedPeers++
                                        }
                                    }
                                }
                            }
                            if (confirmedPeers < activeSockets.size - 1) {
                                delay(180L)
                            }
                        }

                        if (confirmedPeers > 0) {
                            useTeamSearch = true
                            leaderOut.write(GarenaPacketCodec.readyForGamePacket(leaderId, region, leaderKey, leaderIv))
                            leaderOut.flush()
                            delay(450L)
                            leaderOut.write(GarenaPacketCodec.startTeamMatchPacket(leaderId, region, leaderKey, leaderIv))
                            leaderOut.flush()
                        } else {
                            // Never fabricate a fake group_id; fall back to clean solo search
                            leaderOut.write(
                                GarenaPacketCodec.buildBrSearchPacket(
                                    region = region,
                                    key = leaderKey,
                                    iv = leaderIv,
                                    clientVersion = ver.remoteVersion
                                )
                            )
                            leaderOut.flush()
                        }
                    } else {
                        // Solo search using start_game_battle_royale with patched region & client version
                        leaderOut.write(
                            GarenaPacketCodec.buildBrSearchPacket(
                                region = region,
                                key = leaderKey,
                                iv = leaderIv,
                                clientVersion = ver.remoteVersion
                            )
                        )
                        leaderOut.flush()
                    }

                    updateSquad { it.copy(status = "BR SEARCH SENT • #$cycle") }
                    onLog(
                        "⚔️ Squad #$squadNum [Cycle #$cycle] BR Search dispatched (${activeSockets.size}/${members.size} bots • SafePlay:${if (overrides.safePlayMode) "ON" else "OFF"})",
                        LogSeverity.ACCENT
                    )

                    val scratch = ByteArrayOutputStream()
                    leaderSocket.soTimeout = 1500
                    val leaderIn = leaderSocket.getInputStream()
                    var elapsedMs = 0L
                    var matchDispatched = false
                    var lastHttpPingAt = System.currentTimeMillis()
                    val startSearchAt = System.currentTimeMillis()

                    while (currentCoroutineContext().isActive && elapsedMs < 40_000L) {
                        val ka = GarenaPacketCodec.keepAlivePacket(region)
                        activeSockets.forEach { (_, s) ->
                            runCatching {
                                s.getOutputStream().write(ka)
                                s.getOutputStream().flush()
                            }
                        }
                        infoSockets.forEach { s ->
                            runCatching {
                                s.getOutputStream().write(ka)
                                s.getOutputStream().flush()
                            }
                        }

                        if (hasNet && overrides.enableHttpPing &&
                            (System.currentTimeMillis() - lastHttpPingAt) >= overrides.pingIntervalMs
                        ) {
                            lastHttpPingAt = System.currentTimeMillis()
                            pingGarenaLoginServer(
                                client = httpClient,
                                accountId = leaderId,
                                jwt = leaderAccount.jwtToken,
                                majorBase = ver.majorBase,
                                releaseVer = ver.releaseVersion,
                                overrides = overrides
                            )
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
                                val udpParams = parseMatchFoundFrame(frame)
                                if (udpParams != null) {
                                    matchDispatched = true
                                    updateSquad { it.copy(status = "IN MATCH (UDP) • ${udpParams.serverIpPort}") }
                                    onLog(
                                        "🎯 Squad #$squadNum Match Dispatched! UDP -> ${udpParams.serverIpPort} (Room ${udpParams.matchCode})",
                                        LogSeverity.SUCCESS
                                    )
                                    // Match br_engine.py:3927 — detach & close TCP gateway writer on match handoff
                                    activeSockets.forEach { (_, s) -> runCatching { s.close() } }
                                    activeSockets.clear()

                                    val matchDone = runUdpMatchSession(
                                        account = leaderAccount,
                                        params = udpParams,
                                        region = region,
                                        ver = ver,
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
                                    delay(overrides.newMatchDelayMs)
                                    break
                                }
                            }
                        }

                        val kaWait = bypassKaJitterMs(overrides.startMatchIntervalMs.coerceIn(1500L, 4000L), overrides)
                        delay(kaWait)
                        elapsedMs = System.currentTimeMillis() - startSearchAt
                        runCatching {
                            if (useTeamSearch && activeSockets.size > 1) {
                                leaderOut.write(GarenaPacketCodec.startTeamMatchPacket(leaderId, region, leaderKey, leaderIv))
                            } else {
                                leaderOut.write(
                                    GarenaPacketCodec.buildBrSearchPacket(
                                        region = region,
                                        key = leaderKey,
                                        iv = leaderIv,
                                        clientVersion = ver.remoteVersion
                                    )
                                )
                            }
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
                    infoSockets.forEach { s -> runCatching { s.close() } }
                }
            } else {
                val pingOk = if (hasNet && overrides.enableHttpPing && leader.jwtToken.isNotBlank()) {
                    val lid = leader.accountId.toLongOrNull() ?: leader.uid.toLongOrNull() ?: 0L
                    pingGarenaLoginServer(httpClient, lid, leader.jwtToken, ver.majorBase, ver.releaseVersion, overrides)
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
                        "🌐 Squad #$squadNum [${leader.name}] Gateway TCP blocked on network — HTTP /Ping active (${ver.majorBase})"
                    } else {
                        "⚠ Squad #$squadNum Waiting for network/gateway recovery..."
                    },
                    LogSeverity.WARNING
                )
                delay(bypassTimingJitterMs(4500L, 800L, overrides))
            }

            cycle++
            delay(bypassTimingJitterMs(1500L, 450L, overrides))
        }
    }

    private fun connectInformationalGateway(
        account: BotAccount,
        region: String
    ): Socket? {
        val ep = account.informationalAddr.trim()
        if (!ep.contains(":") || ep.endsWith(":39699")) return null
        return connectAndHandshakeGateway(account, region, type = "ChaT", overrideAddr = ep)
    }

    private fun connectAndHandshakeGateway(
        account: BotAccount,
        region: String,
        type: String = "OnLine",
        overrideAddr: String? = null
    ): Socket? {
        val ep = (overrideAddr ?: account.functionalAddr).ifBlank { "202.81.106.94:39699" }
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
            val key = account.aesKeyBytes()
            val iv = account.aesIvBytes()

            val startup = GarenaPacketCodec.buildTcpStartupPacket(
                accountId = accountId,
                jwtToken = account.jwtToken,
                serverTime = serverTime,
                key = key,
                iv = iv,
                region = region,
                type = type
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
        val matchCode: String,
        val matchAccountId: Long?,
        val blockVal: Long
    )

    private fun parseMatchFoundFrame(frame: ByteArray): UdpMatchParams? {
        val offsets = listOf(5, 4, 3, 6, 2, 0)
        for (off in offsets) {
            if (off >= frame.size) continue
            val parsed = runCatching {
                val top = ProtoWireCodec.decodeRawFields(frame.copyOfRange(off, frame.size))
                val r5Bytes = top[5] as? ByteArray ?: return@runCatching null
                val r5 = ProtoWireCodec.decodeRawFields(r5Bytes)
                val ipPort = (r5[2] as? ByteArray)?.toString(StandardCharsets.UTF_8)?.trim() ?: return@runCatching null
                val udpKey = (r5[3] as? ByteArray)?.toString(StandardCharsets.UTF_8)?.trim() ?: return@runCatching null
                val token = (r5[4] as? ByteArray)?.toString(StandardCharsets.UTF_8)?.trim() ?: return@runCatching null
                val matchCode = ((top[42] ?: r5[42]) as? ByteArray)?.toString(StandardCharsets.UTF_8)?.trim() ?: "30142"
                val matchAccId = top[1] as? Long
                val blockVal = (r5[1] as? Long) ?: 0L
                if (!ipPort.contains(":")) return@runCatching null
                UdpMatchParams(ipPort, udpKey, token, matchCode, matchAccId, blockVal)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    /**
     * Real OICQ TEA-CBC + CRC7 + masked-layout UDP BR session ported 1:1 from br_engine.py:play_game.
     * Sends zero 104/105 fire spam; performs HELLO -> ACK -> 447/448 startup -> cmd 3/2000/2001 sync.
     */
    private suspend fun runUdpMatchSession(
        account: BotAccount,
        params: UdpMatchParams,
        region: String,
        ver: VersionConfig,
        overrides: VaultRuntimeOverrides,
        onLog: (String, LogSeverity) -> Unit
    ): Boolean {
        val parts = params.serverIpPort.split(":", limit = 2)
        val ip = parts[0]
        val port = parts.getOrNull(1)?.toIntOrNull() ?: return false
        val udpKeyBytes = CryptoUtils.hexToBytes(params.udpKeyHex)
        if (udpKeyBytes.size < 16) return false

        val accountId = params.matchAccountId
            ?: account.accountId.toLongOrNull()
            ?: account.uid.toLongOrNull()
            ?: return false

        return runCatching {
            DatagramSocket().use { udpSocket ->
                udpSocket.soTimeout = 160
                val addr = InetAddress.getByName(ip)

                val helloWait = bypassHelloDelayMs(overrides)
                if (helloWait > 0L) delay(helloWait)

                val hello = GarenaPacketCodec.buildUdpHelloPacket(accountId, udpKeyBytes, params.matchCode)
                udpSocket.send(DatagramPacket(hello, hello.size, addr, port))
                onLog("🚀 [${account.name}] UDP HELLO -> ${params.serverIpPort} ($region)", LogSeverity.INFO)

                val (thunderPkt, sharmaPkt) = GarenaPacketCodec.buildMatchStartupPackets(
                    token = params.token,
                    udpKeyBytes = udpKeyBytes,
                    matchCode = params.matchCode,
                    accountId = accountId,
                    blockVal = params.blockVal,
                    serverIpPort = params.serverIpPort,
                    region = region,
                    clientVersion = ver.remoteVersion,
                    clientVersionCode = overrides.gameVersionCode,
                    accessToken = account.accessToken,
                    modeId = overrides.brModeId,
                    mapId = overrides.brMapId
                )

                var ackState = "waiting_for_hello_reply"
                var thunderSent = false
                var slot: Int? = null
                var hasServerPos = false
                var serverUpdateSeq = 0
                var seenMoveSeq = -1
                var pos = Triple(0L, 0L, 0L)
                var serverPos = Triple(0L, 0L, 0L)
                var physxState = 0
                var velY = 0L
                var pendingAck: Int? = null
                var rttMs = 45
                var tickVal = 60L
                var prevPhysx: Int? = null
                var heading = (random.nextDouble() * 2.0 * Math.PI) - Math.PI
                var anchor = Triple(0L, 0L, 0L)
                var targetX = 0L
                var targetZ = 0L
                var targetSetAt = 0L
                var lastMoveSentAt = 0L
                var lastTick2000At = 0L
                var lastPingAt = 0L
                val pingKeys = intArrayOf(0x66, 0x6D, 0x69, 0x6C, 0x6B, 0x6E, 0x6F, 0x70)
                val moveMsgKeys = intArrayOf(100, 101, 102, 103, 104, 105, 106, 107, 108, 109)
                var pingIdx = 0

                suspend fun deliverStartup() {
                    if (thunderSent) return
                    udpSocket.send(DatagramPacket(thunderPkt, thunderPkt.size, addr, port))
                    thunderSent = true
                    delay(bypassTimingJitterMs(100L, 40L, overrides))
                    val ack = GarenaPacketCodec.buildUdpAckPacket(udpKeyBytes, params.matchCode)
                    udpSocket.send(DatagramPacket(ack, ack.size, addr, port))
                    delay(bypassTimingJitterMs(200L, 50L, overrides))
                    udpSocket.send(DatagramPacket(sharmaPkt, sharmaPkt.size, addr, port))
                    ackState = "thunder_sharma_sent"
                    onLog("✔ [${account.name}] Startup 447/448 delivered cleanly", LogSeverity.SUCCESS)
                }

                val recvBuf = ByteArray(4096)
                val startTime = System.currentTimeMillis()
                var lastActivity = startTime
                val maxMatchDurationMs = 1_500_000L

                while (currentCoroutineContext().isActive && (System.currentTimeMillis() - startTime) < maxMatchDurationMs) {
                    val now = System.currentTimeMillis()

                    if (ackState == "ready_to_send_thunder" && !thunderSent) {
                        deliverStartup()
                    }

                    // Send periodic cmd 3 keepalive ping + cmd 2000/2001 movement (ONLY after server spawn position arrives)
                    if (thunderSent) {
                        if ((now - lastPingAt) >= 2800L) {
                            lastPingAt = now
                            val pk = pingKeys[pingIdx % pingKeys.size]
                            pingIdx++
                            val pingPkt = GarenaPacketCodec.buildUdpPingPacket(
                                udpKey = udpKeyBytes,
                                matchCode = params.matchCode,
                                msgKey = pk,
                                counterMs = ((now - startTime) + 120_000L)
                            )
                            udpSocket.send(DatagramPacket(pingPkt, pingPkt.size, addr, port))
                        }

                        if (slot != null && hasServerPos && (now - lastTick2000At) >= 1850L) {
                            lastTick2000At = now
                            if (prevPhysx != null && prevPhysx != physxState && (physxState == 3 || physxState == 4)) {
                                tickVal = 60L
                            }
                            prevPhysx = physxState
                            tickVal += 60L
                            val ackOrd = pendingAck?.also { pendingAck = null }
                            val tPkt = GarenaPacketCodec.buildPhaseTick2000Packet(
                                udpKey = udpKeyBytes,
                                matchCode = params.matchCode,
                                msgKey = moveMsgKeys[random.nextInt(moveMsgKeys.size)],
                                tickVal = tickVal,
                                ackOrder = ackOrd
                            )
                            udpSocket.send(DatagramPacket(tPkt, tPkt.size, addr, port))
                        }

                        if (slot != null && hasServerPos && (now - lastMoveSentAt) >= 160L) {
                            if (seenMoveSeq != serverUpdateSeq) {
                                seenMoveSeq = serverUpdateSeq
                                val (sx, sy, sz) = serverPos
                                if (physxState != 0 ||
                                    hypot((sx - pos.first).toDouble(), (sz - pos.third).toDouble()) > 800.0 ||
                                    kotlin.math.abs(sy - pos.second) > 300.0
                                ) {
                                    pos = serverPos
                                    if (physxState == 0) anchor = serverPos
                                }
                            }
                            val dtMs = if (lastMoveSentAt == 0L) 160L else max(10L, now - lastMoveSentAt)
                            lastMoveSentAt = now
                            val (stick, moveIn, vel, pose) = if (physxState != 0) {
                                val mi = if (physxState == 2 || physxState == 4) (-71L to 71L) else (0L to 0L)
                                val ux = (sin(heading) * 100.0).roundToLong()
                                val uz = (cos(heading) * 100.0).roundToLong()
                                heading += (random.nextDouble() - 0.5) * 0.16
                                val p = if (physxState == 4) 5 else 0
                                listOf(Triple(ux, 0L, uz), mi, Triple(0L, velY, 0L), p)
                            } else {
                                if (targetSetAt == 0L || (now - targetSetAt) > 8000L) {
                                    val ang = (random.nextDouble() * 2.0 * Math.PI) - Math.PI
                                    val dist = 400.0 + random.nextDouble() * 2100.0
                                    targetX = (anchor.first + sin(ang) * dist).roundToLong()
                                    targetZ = (anchor.third + cos(ang) * dist).roundToLong()
                                    targetSetAt = now
                                }
                                val dx = (targetX - pos.first).toDouble()
                                val dz = (targetZ - pos.third).toDouble()
                                val ux = sin(heading)
                                val uz = cos(heading)
                                val want = atan2(dx, dz)
                                val diff = wrapAngleRad(want - heading)
                                val maxTurn = Math.toRadians(18.0)
                                heading += max(-maxTurn, min(maxTurn, diff))
                                val step = 450.0 * (0.85 + random.nextDouble() * 0.2) * dtMs / 100.0
                                if (hypot(dx, dz) < 120.0) {
                                    targetSetAt = 0L
                                    listOf(
                                        Triple((ux * 100).roundToLong(), 0L, (uz * 100).roundToLong()),
                                        0L to 0L,
                                        Triple(0L, 0L, 0L),
                                        0
                                    )
                                } else {
                                    pos = Triple(
                                        pos.first + (sin(heading) * step).roundToLong(),
                                        pos.second,
                                        pos.third + (cos(heading) * step).roundToLong()
                                    )
                                    val sx = (sin(heading) * 100.0).roundToLong()
                                    val sz = (cos(heading) * 100.0).roundToLong()
                                    val vx = (sin(heading) * 450.0).roundToLong()
                                    val vz = (cos(heading) * 450.0).roundToLong()
                                    listOf(Triple(sx, 0L, sz), sx to sz, Triple(vx, 0L, vz), 2)
                                }
                            }
                            @Suppress("UNCHECKED_CAST")
                            val sTriple = stick as Triple<Long, Long, Long>
                            @Suppress("UNCHECKED_CAST")
                            val mPair = moveIn as Pair<Long, Long>
                            @Suppress("UNCHECKED_CAST")
                            val vTriple = vel as Triple<Long, Long, Long>
                            val poseInt = pose as Int
                            val ackOrd = pendingAck?.also { pendingAck = null }

                            val mvPkt = GarenaPacketCodec.buildPlayerStateSync2001Packet(
                                udpKey = udpKeyBytes,
                                matchCode = params.matchCode,
                                msgKey = moveMsgKeys[random.nextInt(moveMsgKeys.size)],
                                slot = slot,
                                pos = pos,
                                stick = sTriple,
                                moveInput = mPair,
                                vel = vTriple,
                                physxState = physxState,
                                physxPose = poseInt,
                                facing = Triple(sin(heading).toFloat(), 0.0f, cos(heading).toFloat()),
                                netTick = rttMs.coerceIn(10, 1000),
                                counterMs = (now - startTime),
                                ackOrder = ackOrd
                            )
                            udpSocket.send(DatagramPacket(mvPkt, mvPkt.size, addr, port))
                        }
                    }

                    val incoming = DatagramPacket(recvBuf, recvBuf.size)
                    val gotPacket = runCatching {
                        udpSocket.receive(incoming)
                        true
                    }.getOrDefault(false)

                    if (gotPacket && incoming.length >= 8) {
                        lastActivity = System.currentTimeMillis()
                        val rawBytes = recvBuf.copyOfRange(0, incoming.length)
                        val frame = GarenaPacketCodec.decodePacket(rawBytes, udpKeyBytes, params.matchCode)
                        if (frame != null) {
                            if (frame.kind == "RUDP") {
                                val oid = frame.orderId
                                if (oid != null) {
                                    val curPending = pendingAck
                                    if (curPending == null || ((oid - curPending) and 0xFFFF) < 0x8000) {
                                        pendingAck = oid
                                    }
                                }
                            }
                            when (frame.cmd) {
                                103, 107 -> return@use true
                                101 -> {
                                    val ack = GarenaPacketCodec.buildUdpAckPacket(udpKeyBytes, params.matchCode)
                                    udpSocket.send(DatagramPacket(ack, ack.size, addr, port))
                                }
                                1 -> {
                                    if (ackState == "waiting_for_hello_reply") {
                                        val ack = GarenaPacketCodec.buildUdpAckPacket(udpKeyBytes, params.matchCode)
                                        udpSocket.send(DatagramPacket(ack, ack.size, addr, port))
                                        ackState = "ack_sent_waiting"
                                    }
                                }
                                2 -> {
                                    if (ackState == "waiting_for_hello_reply") {
                                        val ack = GarenaPacketCodec.buildUdpAckPacket(
                                            udpKeyBytes,
                                            params.matchCode,
                                            content = if (frame.content.isNotEmpty()) frame.content else byteArrayOf(0x01, 0x00)
                                        )
                                        udpSocket.send(DatagramPacket(ack, ack.size, addr, port))
                                    }
                                    if (!thunderSent) {
                                        ackState = "ready_to_send_thunder"
                                        deliverStartup()
                                    }
                                }
                                3 -> {
                                    if (frame.content.size >= 4) {
                                        val counterVal = ByteBuffer.wrap(frame.content, 0, 4)
                                            .order(ByteOrder.LITTLE_ENDIAN)
                                            .int
                                        rttMs = 45
                                        val reply = GarenaPacketCodec.buildUdpPingPacket(
                                            udpKey = udpKeyBytes,
                                            matchCode = params.matchCode,
                                            msgKey = 0x6D,
                                            counterMs = counterVal.toLong() and 0xFFFFFFFFL
                                        )
                                        udpSocket.send(DatagramPacket(reply, reply.size, addr, port))
                                    }
                                }
                                GarenaPacketCodec.MSG_PLAYER_STATE_SYNC -> {
                                    val vars = GarenaPacketCodec.readVarints(frame.content)
                                    if (vars.size >= 16 && vars[0] == 0L && vars[1] == 2L) {
                                        slot = vars[2].toInt()
                                        val sx = GarenaPacketCodec.zigzagDecodeSigned(vars[3])
                                        val sy = GarenaPacketCodec.zigzagDecodeSigned(vars[4])
                                        val sz = GarenaPacketCodec.zigzagDecodeSigned(vars[5])
                                        velY = GarenaPacketCodec.zigzagDecodeSigned(vars[12])
                                        val px = vars[14].toInt()
                                        serverPos = Triple(sx, sy, sz)
                                        if (!hasServerPos) {
                                            pos = serverPos
                                            anchor = serverPos
                                            hasServerPos = true
                                        }
                                        serverUpdateSeq++
                                        physxState = px
                                    }
                                }
                            }
                        }
                    } else if (!thunderSent) {
                        val idleMs = System.currentTimeMillis() - lastActivity
                        if (idleMs > 3000L && ackState == "waiting_for_hello_reply") {
                            udpSocket.send(DatagramPacket(hello, hello.size, addr, port))
                            lastActivity = System.currentTimeMillis()
                        }
                        if ((System.currentTimeMillis() - startTime) > 15_000L) {
                            break
                        }
                    } else if ((System.currentTimeMillis() - lastActivity) > overrides.matchIdleTimeoutMs) {
                        break
                    }
                }
                thunderSent
            }
        }.getOrDefault(false)
    }

    private fun <T> executeDirect(
        client: OkHttpClient,
        request: Request,
        handler: (Response) -> T
    ): T {
        return client.newCall(request).execute().use(handler)
    }

    private fun resolveGaSv(overrides: VaultRuntimeOverrides): String =
        overrides.customXGaSv.ifBlank { (syncedNowMs() / 1000L).toString() }

    private fun syncedNowMs(): Long = System.currentTimeMillis() + utcOffsetMs.get()

    private fun currentServerUtcString(client: OkHttpClient): String {
        if (!utcSynced) {
            utcSynced = true
            runCatching {
                val req = Request.Builder().url("https://www.google.com").head().build()
                executeDirect(client, req) { resp ->
                    val dateHdr = resp.header("Date") ?: return@executeDirect
                    val rfc = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                    val parsed = rfc.parse(dateHdr)?.time ?: return@executeDirect
                    utcOffsetMs.set(parsed - System.currentTimeMillis())
                }
            }
        }
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return df.format(Date(syncedNowMs()))
    }

    /**
     * Exact POST /Ping binary heartbeat matching br_engine.py:send_ping (lines 1921-1939).
     */
    private fun pingGarenaLoginServer(
        client: OkHttpClient,
        accountId: Long,
        jwt: String,
        majorBase: String,
        releaseVer: String,
        overrides: VaultRuntimeOverrides
    ): Boolean {
        val pingTarget = overrides.pingUrl.takeIf { it.startsWith("http") }
            ?: "${majorBase.trimEnd('/')}/Ping"
        val formMedia = "application/x-www-form-urlencoded".toMediaType()
        val payload = GarenaPacketCodec.buildHttpPingPayload(accountId)
        return runCatching {
            val builder = Request.Builder()
                .url(pingTarget)
                .header("Accept", "*/*")
                .header("ReleaseVersion", releaseVer)
                .header("X-GA", "v1 1")
                .header("X-Unity-Version", "2018.4.12f1")
                .header("User-Agent", "UnityPlayer/2018.4.12f1 (UnityWebRequest/1.0, libcurl/8.5.0-DEV)")
            if (jwt.isNotBlank()) {
                builder.header("Authorization", "Bearer $jwt")
            }
            val req = builder.post(payload.toRequestBody(formMedia)).build()
            executeDirect(client, req) { it.code == 200 }
        }.getOrDefault(false)
    }

    private fun defaultVersionConfig(region: String, overrides: VaultRuntimeOverrides): VersionConfig {
        val isIndia = region.uppercase() in listOf("IND", "IN")
        val remVer = overrides.gameVersion.takeIf { it.startsWith("1.134") } ?: "1.134.21"
        return VersionConfig(
            releaseVersion = overrides.releaseVersion,
            remoteVersion = remVer,
            majorBase = overrides.urlMajorLogin.substringBeforeLast("/MajorLogin").trimEnd('/')
                .ifBlank { "https://loginbp.ppmainecoonghj.com" },
            apiBase = overrides.urlGuestRegister.substringBefore("/api/").trimEnd('/')
                .ifBlank { "https://100067.connect.garena.com" },
            vercfgSign = if (isIndia) "1.763c4ba554933976" else "1.ca0297f5195a4bdf"
        )
    }

    /**
     * Matches _mini_check_version in main.py lines 3767-3796.
     */
    private fun fetchVersionConfig(
        client: OkHttpClient,
        region: String,
        overrides: VaultRuntimeOverrides
    ): VersionConfig {
        val reg = region.uppercase().ifBlank { "BD" }
        val aliases = if (reg == "IND" || reg == "IN") listOf("IND", "IN") else listOf("BD")
        val queryAppVer = if (overrides.gameVersion.startsWith("1.134")) overrides.gameVersion else "1.134.14"
        val defaultVer = defaultVersionConfig(reg, overrides)

        for (regCode in aliases) {
            val lang = if (regCode == "BD") "bn" else if (regCode in listOf("IND", "IN")) "hi" else "en"
            val candidates = listOf(
                "https://version.ggwhitehawk.com/live/ver.php?version=$queryAppVer&lang=$lang" +
                    "&device=android&channel=android&appstore=googleplay&region=$regCode" +
                    "&whitelist_version=1.3.0&whitelist_sp_version=1.0.0",
                "https://version.ggwhitehawk.com/live/ver.php?version=$queryAppVer&lang=en" +
                    "&device=android&channel=android&appstore=googleplay&region=ID" +
                    "&whitelist_version=1.3.0&whitelist_sp_version=1.0.0"
            )
            for (url in candidates) {
                val parsed = runCatching {
                    val req = Request.Builder().url(url).get().build()
                    executeDirect(client, req) { resp ->
                        if (!resp.isSuccessful) return@executeDirect null
                        val json = JSONObject(resp.body?.string().orEmpty())
                        val su = json.optString("server_url").trim().trimEnd('/')
                        if (su.isBlank()) return@executeDirect null
                        val gopFirst = json.optString("gop_url")
                            .split(";")
                            .map { it.trim().trimEnd('/') }
                            .firstOrNull { it.startsWith("http") }
                            ?: "https://100067.connect.garena.com"
                        VersionConfig(
                            releaseVersion = json.optString("latest_release_version").ifBlank { defaultVer.releaseVersion },
                            remoteVersion = json.optString("remote_version").ifBlank { queryAppVer },
                            majorBase = su,
                            apiBase = gopFirst,
                            vercfgSign = json.optString("vercfg_sign").ifBlank { defaultVer.vercfgSign }
                        )
                    }
                }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        return defaultVer
    }

    private fun extractAccountIdFromJwt(jwt: String): Long? {
        return runCatching {
            val part = jwt.split(".").getOrNull(1) ?: return@runCatching null
            val padded = part + "=".repeat((4 - (part.length % 4)) % 4)
            val json = JSONObject(String(Base64.decode(padded, Base64.URL_SAFE), StandardCharsets.UTF_8))
            val cand = json.optLong("account_id", 0L).takeIf { it > 0L }
                ?: json.optLong("external_id", 0L).takeIf { it > 0L }
                ?: json.optLong("uid", 0L).takeIf { it > 0L }
            cand
        }.getOrNull()
    }

    private fun deterministicAdDeviceId(uid: String): String {
        val uuid = UUID.nameUUIDFromBytes("sr-google-$uid".toByteArray(StandardCharsets.UTF_8))
        return "Google|$uuid"
    }

    private fun deterministicTokenDeviceId(uid: String): String {
        val uuid = UUID.nameUUIDFromBytes("sr-tok-$uid".toByteArray(StandardCharsets.UTF_8))
        return "02-$uuid"
    }

    private suspend fun refreshExistingAccountSession(
        client: OkHttpClient,
        account: BotAccount,
        ver: VersionConfig,
        overrides: VaultRuntimeOverrides
    ): Pair<BotAccount?, String?> {
        return runCatching {
            val reg = account.region.uppercase().ifBlank { "BD" }
            val unityUa = UNITY_PLAYER_UA
            val oauthUa = buildOAuthUserAgent(reg, ver.remoteVersion, overrides)
            val tokDevId = account.deviceId.ifBlank { deterministicTokenDeviceId(account.uid) }
            val jsonMedia = "application/json; charset=utf-8".toMediaType()
            val effectiveCookie = overrides.customCookie.ifBlank { GarenaPacketCodec.DATADOME_SHARED_COOKIE }
            val banCodes = setOf(1013L, 1014L, 1015L, 10013L, 10014L, 10015L, 4026531857L)
            val banWords = listOf("ban", "suspend", "frozen", "freeze", "terminated", "blocked", "disabled", "restricted")

            // 1. Legacy Dalvik /oauth/guest/token/grant FIRST (exact br_engine.py:1035-1065) + ban code detection
            var tokenOutcomeBan: String? = null
            val (_, v2TokUrl, legacyTokUrl) = resolveTokenGrantUrls(ver.apiBase, overrides)
            var accessAndOpen: Pair<String, String>? = runCatching {
                val form = FormBody.Builder()
                    .add("uid", account.uid)
                    .add("password", account.password)
                    .add("response_type", "token")
                    .add("client_type", "2")
                    .add("client_secret", CryptoUtils.HEX_KEY)
                    .add("client_id", "100067")
                    .build()
                val tokReq = Request.Builder()
                    .url(legacyTokUrl)
                    .header("User-Agent", DALVIK_USER_AGENT)
                    .header("Accept-Encoding", "gzip, deflate, br")
                    .header("Connection", "close")
                    .post(form)
                    .build()
                executeDirect(client, tokReq) { resp ->
                    if (resp.code == 403) {
                        tokenOutcomeBan = "Account suspended/banned (HTTP 403)"
                        return@executeDirect null
                    }
                    if (!resp.isSuccessful) return@executeDirect null
                    val obj = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull()
                        ?: return@executeDirect null
                    val at = obj.optString("access_token").ifBlank { obj.optJSONObject("data")?.optString("access_token").orEmpty() }
                    val oid = obj.optString("open_id").ifBlank { obj.optJSONObject("data")?.optString("open_id").orEmpty() }
                    if (at.isNotBlank() && oid.isNotBlank()) return@executeDirect at to oid
                    val errCode = obj.optLong("error_code", obj.optLong("code", obj.optLong("errno", 0L)))
                    val errMsg = (obj.optString("error_message").ifBlank { obj.optString("msg") }).lowercase()
                    if (errCode in banCodes || banWords.any { errMsg.contains(it) }) {
                        tokenOutcomeBan = "Account suspended/banned (code=$errCode)"
                    }
                    null
                }
            }.getOrNull()

            if (tokenOutcomeBan != null) {
                return null to tokenOutcomeBan
            }

            // 2. Fallback to v2 HMAC-signed token:grant ONLY if legacy returned non-ban miss
            if (accessAndOpen == null) {
                val v2Payload =
                    """{"client_id":100067,"client_secret":"${CryptoUtils.HEX_KEY}","client_type":2,"device_id":"$tokDevId","password":"${account.password}","response_type":"token","uid":${account.uid}}"""
                val v2Sig = CryptoUtils.hmacSha256Hex(v2Payload)
                for (sendCookie in listOf(true, false)) {
                    val v2Builder = Request.Builder()
                        .url(v2TokUrl)
                        .header("Connection", "Keep-Alive")
                        .header("Accept", "application/json")
                        .header("Accept-Encoding", "gzip")
                        .header("User-Agent", oauthUa)
                        .header("Authorization", "Signature $v2Sig")
                    if (sendCookie) v2Builder.header("Cookie", effectiveCookie)
                    accessAndOpen = runCatching {
                        executeDirect(client, v2Builder.post(v2Payload.toRequestBody(jsonMedia)).build()) { resp ->
                            if (!resp.isSuccessful) return@executeDirect null
                            val (at, oid, err) = parseTokenGrantJson(resp.body?.string().orEmpty())
                            if (err?.startsWith("BANNED:") == true) {
                                tokenOutcomeBan = err.removePrefix("BANNED:")
                                return@executeDirect null
                            }
                            if (err != null || at.isBlank() || oid.isBlank()) null else at to oid
                        }
                    }.getOrNull()
                    if (accessAndOpen != null || tokenOutcomeBan != null) break
                }
            }

            if (tokenOutcomeBan != null) {
                return null to tokenOutcomeBan
            }
            val (accessToken, openId) = accessAndOpen ?: return null to null

            val langCode = if (reg == "BD") "bn" else if (reg == "IND" || reg == "IN") "hi" else "en"
            val adDevId = deterministicAdDeviceId(account.uid)
            val stableIp = account.ip.ifBlank { randomRegionalIp(reg) }
            val loadedProfile = repository.loadDeviceProfile(account.uid)
                ?: WorkspaceDataRepository.pickDiverseDeviceSpec(account.uid, adDevId, stableIp)
            val effectiveProfile = loadedProfile.copy(
                uniqueDeviceId = loadedProfile.uniqueDeviceId.ifBlank { adDevId },
                clientIp = loadedProfile.clientIp.ifBlank { stableIp }
            )
            val utcTimeStr = currentServerUtcString(client)
            val (encLogin, _) = GarenaPacketCodec.buildLoginAndDataPayloads(
                accessToken = accessToken,
                openId = openId,
                gameVersion = ver.remoteVersion,
                langCode = langCode,
                region = reg,
                clientIp = effectiveProfile.clientIp,
                deviceId = effectiveProfile.uniqueDeviceId,
                vercfgSign = ver.vercfgSign,
                deviceProfile = effectiveProfile,
                serverTimeStrUtc = utcTimeStr
            )

            // Use br_engine.py UnityPlayer/2018.4.12f1 + application/x-www-form-urlencoded for existing runtime login
            val majorLoginUrl = resolveMajorUrl(
                verMajorBase = ver.majorBase,
                overrideUrl = overrides.urlMajorLogin,
                defaultOverrideUrl = VaultRuntimeOverrides().urlMajorLogin,
                endpointPath = "MajorLogin"
            )
            val outcome = executeMajorLogin(
                client = client,
                url = majorLoginUrl,
                releaseVersion = ver.releaseVersion,
                ua = unityUa,
                accessToken = "",
                overrides = overrides,
                payload = encLogin,
                useFormContentType = true
            )
            if (outcome.banReason != null) {
                return null to outcome.banReason
            }
            val parsed = outcome.parsed ?: return null to null
            val clientBase = (parsed.url?.trimEnd('/')).orEmpty().ifBlank {
                resolveClanUrlForRegion(reg)
            }
            val loginData = executeGetLoginData(
                client = client,
                url = "$clientBase/GetLoginData",
                jwt = parsed.jwt,
                releaseVersion = ver.releaseVersion,
                ua = unityUa,
                overrides = overrides,
                payload = encLogin,
                useFormContentType = true
            )

            val resolvedId = loginData?.accountId ?: parsed.accountId ?: extractAccountIdFromJwt(parsed.jwt)
                ?: account.accountId.toLongOrNull() ?: 0L

            account.copy(
                accountId = resolvedId.toString(),
                name = loginData?.nickname ?: account.name,
                level = loginData?.level ?: account.level,
                ip = effectiveProfile.clientIp,
                deviceId = tokDevId,
                jwtToken = parsed.jwt,
                accessToken = accessToken,
                serverUrl = clientBase,
                functionalAddr = loginData?.functionalAddr ?: account.functionalAddr.ifBlank { "202.81.106.94:39699" },
                informationalAddr = loginData?.informationalAddr ?: account.informationalAddr.ifBlank { "202.81.106.13:39801" },
                aesAkHex = parsed.aesKeyBytes?.let { CryptoUtils.bytesToHex(it) } ?: account.aesAkHex,
                ivIHex = parsed.aesIvBytes?.let { CryptoUtils.bytesToHex(it) } ?: account.ivIHex,
                serverTime = parsed.serverTime ?: (syncedNowMs() / 1000L)
            ) to null
        }.getOrElse { null to null }
    }

    /**
     * Exact guest registration & activation pipeline matching main.py:_mini_register_one (lines 3912-4075),
     * hardened with cookie-less DataDome retries and Dalvik legacy /oauth/guest/register & token/grant fallbacks.
     */
    private fun attemptLiveGuestRegister(
        client: OkHttpClient,
        region: String,
        guildId: String,
        ver: VersionConfig,
        overrides: VaultRuntimeOverrides,
        onLog: (String, LogSeverity) -> Unit = { _, _ -> }
    ): Pair<RegisteredGuestOutcome?, String?> {
        return try {
            val rawReg = region.uppercase().ifBlank { "BD" }
            val reg = if (rawReg == "IN") "IND" else rawReg
            val pfx = overrides.nickPrefix.ifBlank { "SR" }
            val digitLen = overrides.nickDigitCount.coerceIn(3, 8)
            val bound = Math.pow(10.0, digitLen.toDouble()).toInt().coerceAtLeast(1000)
            val digits = String.format(Locale.US, "%0${digitLen}d", random.nextInt(bound))
            val altDigits = String.format(Locale.US, "%06d", random.nextInt(1_000_000))
            val nickCandidates = listOf(
                "$pfx$digits".take(12),
                "${pfx}_${altDigits.take(4)}".take(12),
                "SR${100000 + random.nextInt(899999)}"
            ).distinct()
            val password = "SR24_${randomMixedAlphaNum(8)}"
            val clientIp = randomRegionalIp(reg)
            val ua = buildOAuthUserAgent(reg, ver.remoteVersion, overrides)

            val guestRegUrls = resolveGuestRegisterUrls(ver.apiBase, overrides)
            val (v2TokPrimaryUrl, v2TokDefaultUrl, legacyTokUrl) = resolveTokenGrantUrls(ver.apiBase, overrides)
            val majorBase = ver.majorBase.trimEnd('/').ifBlank { "https://loginbp.ppmainecoonghj.com" }
            val defaults = VaultRuntimeOverrides()
            val majorRegUrl = resolveMajorUrl(majorBase, overrides.urlMajorRegister, defaults.urlMajorRegister, "MajorRegister")
            val majorLoginUrl = resolveMajorUrl(majorBase, overrides.urlMajorLogin, defaults.urlMajorLogin, "MajorLogin")
            val chooseRegionUrl = "$majorBase/ChooseRegion"

            val regPayload = """{"app_id":100067,"client_type":2,"password":"$password","source":2}"""
            val jsonMedia = "application/json; charset=utf-8".toMediaType()
            val regSig = CryptoUtils.hmacSha256Hex(regPayload)
            val effectiveGaSv = resolveGaSv(overrides)
            val effectiveCookie = overrides.customCookie.ifBlank { GarenaPacketCodec.DATADOME_SHARED_COOKIE }

            // [1/6] OAuth Guest Register: v2 endpoints (100067 + ffmconnect mirror, fresh session cookie / cookie-less / UA retry)
            var uid: String? = null
            var lastRegError = "guest:register unreachable"
            var rateLimitedCount = 0
            var totalV2Attempts = 0

            fun postV2Register(targetUrl: String, withCookie: Boolean, reqUa: String): Triple<Boolean, Int, String> {
                val builder = Request.Builder()
                    .url(targetUrl)
                    .header("Connection", "Keep-Alive")
                    .header("Accept", "application/json")
                    .header("Accept-Encoding", "gzip")
                    .header("User-Agent", reqUa)
                    .header("Authorization", "Signature $regSig")
                if (withCookie && effectiveCookie.isNotBlank()) {
                    builder.header("Cookie", effectiveCookie)
                }
                return executeDirect(client, builder.post(regPayload.toRequestBody(jsonMedia)).build()) { resp ->
                    Triple(resp.isSuccessful, resp.code, resp.body?.string().orEmpty())
                }
            }

            fun postLegacyCustomRegister(targetUrl: String, withCookie: Boolean): Triple<Boolean, Int, String> {
                val form = FormBody.Builder()
                    .add("app_id", "100067")
                    .add("client_type", "2")
                    .add("password", password)
                    .add("source", "2")
                    .build()
                val builder = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", DALVIK_USER_AGENT)
                    .header("Accept", "application/json")
                    .header("Accept-Encoding", "gzip, deflate")
                    .header("Connection", "close")
                if (withCookie && effectiveCookie.isNotBlank()) {
                    builder.header("Cookie", effectiveCookie)
                }
                return executeDirect(client, builder.post(form).build()) { resp ->
                    Triple(resp.isSuccessful, resp.code, resp.body?.string().orEmpty())
                }
            }

            val v2RegTargets = guestRegUrls.filter { it.contains("/api/v2/") }
            val customNonV2Targets = guestRegUrls.filter { !it.contains("/api/v2/") }

            for ((hostIdx, regUrl) in v2RegTargets.withIndex()) {
                val attemptUa = if (hostIdx == 0) ua else buildOAuthUserAgent(reg, ver.remoteVersion, VaultRuntimeOverrides())
                val cookieModes = if (effectiveCookie.isNotBlank()) listOf(true, false) else listOf(false)
                for (sendCookie in cookieModes) {
                    totalV2Attempts++
                    val res = runCatching { postV2Register(regUrl, withCookie = sendCookie, reqUa = attemptUa) }
                        .getOrElse { ex -> Triple(false, 0, ex.localizedMessage ?: "network error") }
                    val (ok, code, body) = res
                    if (code == 429 || code == 503) {
                        rateLimitedCount++
                        lastRegError = "guest:register HTTP $code"
                        continue
                    }
                    if (code == 403) {
                        // DataDome challenge: CookieJar saved any fresh Set-Cookie; retry once without static cookie
                        lastRegError = "guest:register HTTP 403 (DataDome)"
                        if (sendCookie) continue
                        val freshRes = runCatching {
                            postV2Register(regUrl, withCookie = false, reqUa = buildOAuthUserAgent(reg, ver.remoteVersion, VaultRuntimeOverrides()))
                        }.getOrElse { Triple(false, 0, "network error") }
                        if (freshRes.first) {
                            val (parsedUid, parseErr) = parseGuestRegisterJson(freshRes.third)
                            if (!parsedUid.isNullOrBlank()) {
                                uid = parsedUid
                                break
                            }
                            lastRegError = parseErr ?: lastRegError
                        }
                        continue
                    }
                    if (ok) {
                        val (parsedUid, parseErr) = parseGuestRegisterJson(body)
                        if (!parsedUid.isNullOrBlank()) {
                            uid = parsedUid
                            break
                        }
                        lastRegError = parseErr ?: "guest:register invalid response"
                    } else {
                        lastRegError = if (code > 0) "guest:register HTTP $code" else "guest:register network error"
                    }
                }
                if (uid != null) break
            }

            if (uid == null && totalV2Attempts > 0 && rateLimitedCount >= totalV2Attempts) {
                return null to "RATE_LIMIT"
            }

            if (uid == null && customNonV2Targets.isNotEmpty()) {
                for (legacyRegUrl in customNonV2Targets) {
                    for (sendCookie in listOf(false, true)) {
                        val res = runCatching { postLegacyCustomRegister(legacyRegUrl, withCookie = sendCookie) }
                            .getOrElse { ex -> Triple(false, 0, ex.localizedMessage ?: "network error") }
                        val (ok, code, body) = res
                        if (code == 429 || code == 503) return null to "RATE_LIMIT"
                        if (ok) {
                            val (parsedUid, parseErr) = parseGuestRegisterJson(body)
                            if (!parsedUid.isNullOrBlank()) {
                                uid = parsedUid
                                break
                            }
                            lastRegError = parseErr ?: lastRegError
                        } else if (code > 0 && code != 404) {
                            lastRegError = "custom guest/register HTTP $code ($lastRegError)"
                        }
                    }
                    if (uid != null) break
                }
            }

            val finalUid = uid ?: return null to lastRegError
            val tokenDevId = deterministicTokenDeviceId(finalUid)
            val loginAdId = deterministicAdDeviceId(finalUid)

            // [2/6] Token Grant: v2 (100067 + ffmconnect mirror) + verified legacy Dalvik /oauth/guest/token/grant fallback
            val tokPayload =
                """{"client_id":100067,"client_secret":"${CryptoUtils.HEX_KEY}","client_type":2,"device_id":"$tokenDevId","password":"$password","response_type":"token","uid":$finalUid}"""
            val tokSig = CryptoUtils.hmacSha256Hex(tokPayload)
            var accessToken = ""
            var openId = ""
            var lastTokErr: String? = "token:grant failed"

            val v2TokTargets = listOf(
                v2TokPrimaryUrl,
                v2TokDefaultUrl,
                "https://100067.connect.garena.com/api/v2/oauth/guest/token:grant",
                "https://ffmconnect.ppmainecoonghj.com/api/v2/oauth/guest/token:grant"
            ).distinct()
            for (tokUrl in v2TokTargets) {
                val cookieModes = if (effectiveCookie.isNotBlank()) listOf(true, false) else listOf(false)
                for (sendCookie in cookieModes) {
                    val builder = Request.Builder()
                        .url(tokUrl)
                        .header("Connection", "Keep-Alive")
                        .header("Accept", "application/json")
                        .header("Accept-Encoding", "gzip")
                        .header("User-Agent", ua)
                        .header("Authorization", "Signature $tokSig")
                    if (sendCookie && effectiveCookie.isNotBlank()) {
                        builder.header("Cookie", effectiveCookie)
                    }
                    val attempt = runCatching {
                        executeDirect(client, builder.post(tokPayload.toRequestBody(jsonMedia)).build()) { resp ->
                            if (resp.code == 429 || resp.code == 503) {
                                return@executeDirect Triple("", "", "RATE_LIMIT")
                            }
                            if (!resp.isSuccessful) {
                                return@executeDirect Triple("", "", "token:grant HTTP ${resp.code}")
                            }
                            parseTokenGrantJson(resp.body?.string().orEmpty())
                        }
                    }.getOrElse { ex -> Triple("", "", ex.localizedMessage ?: "token:grant network error") }

                    if (attempt.third?.startsWith("BANNED:") == true) return null to attempt.third
                    if (attempt.third == null && attempt.first.isNotBlank() && attempt.second.isNotBlank()) {
                        accessToken = attempt.first
                        openId = attempt.second
                        lastTokErr = null
                        break
                    }
                    lastTokErr = attempt.third
                }
                if (lastTokErr == null) break
            }

            if (lastTokErr != null) {
                onLog("  ↻ [2/6 token:grant] Trying Dalvik /oauth/guest/token/grant fallback...", LogSeverity.INFO)
                val form = FormBody.Builder()
                    .add("uid", finalUid)
                    .add("password", password)
                    .add("response_type", "token")
                    .add("client_type", "2")
                    .add("client_secret", CryptoUtils.HEX_KEY)
                    .add("client_id", "100067")
                    .build()
                val legacyReq = Request.Builder()
                    .url(legacyTokUrl)
                    .header("User-Agent", DALVIK_USER_AGENT)
                    .header("Accept", "application/json")
                    .header("Accept-Encoding", "gzip, deflate")
                    .header("Connection", "close")
                    .post(form)
                    .build()
                val legacyAttempt = runCatching {
                    executeDirect(client, legacyReq) { resp ->
                        if (resp.code == 429 || resp.code == 503) {
                            return@executeDirect Triple("", "", "RATE_LIMIT")
                        }
                        if (!resp.isSuccessful) {
                            return@executeDirect Triple("", "", "legacy token/grant HTTP ${resp.code} ($lastTokErr)")
                        }
                        parseTokenGrantJson(resp.body?.string().orEmpty())
                    }
                }.getOrElse { ex -> Triple("", "", ex.localizedMessage ?: lastTokErr) }
                if (legacyAttempt.third == "RATE_LIMIT") return null to "RATE_LIMIT"
                if (legacyAttempt.third?.startsWith("BANNED:") == true) return null to legacyAttempt.third
                if (legacyAttempt.third == null && legacyAttempt.first.isNotBlank() && legacyAttempt.second.isNotBlank()) {
                    accessToken = legacyAttempt.first
                    openId = legacyAttempt.second
                    lastTokErr = null
                } else {
                    lastTokErr = legacyAttempt.third ?: lastTokErr
                }
            }

            if (lastTokErr != null || accessToken.isBlank() || openId.isBlank()) {
                return null to (lastTokErr ?: "token:grant failed")
            }

            // [3/6] MajorRegister with _MINI_FIELD_22 + nick candidate + multi-host fallback retries
            val langCode = if (reg == "BD") "bn" else if (reg == "IND") "hi" else "en"
            val octetMedia = "application/octet-stream".toMediaType()
            val formOctMedia = "application/x-www-form-urlencoded".toMediaType()
            val majorRegTargets = listOf(majorRegUrl, "https://loginbp.ppmainecoonghj.com/MajorRegister").distinct()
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
                var hitDirty = false
                for (targetUrl in majorRegTargets) {
                    for (useUnityForm in listOf(false, true)) {
                        val reqUa = if (useUnityForm) UNITY_PLAYER_UA else ua
                        val media = if (useUnityForm) formOctMedia else octetMedia
                        val majorRegReq = Request.Builder()
                            .url(targetUrl)
                            .header("Accept", "*/*")
                            .header("Accept-Encoding", "deflate, gzip")
                            .header("User-Agent", reqUa)
                            .header("ReleaseVersion", ver.releaseVersion)
                            .header("X-GA", "v1 1")
                            .header("X-GA-SV", effectiveGaSv)
                            .header("X-Unity-Version", overrides.unityVersion)
                            .header("Authorization", "Bearer $accessToken")
                            .post(encReg.toRequestBody(media))
                            .build()

                        val (ok, code, errText) = runCatching {
                            executeDirect(client, majorRegReq) { resp ->
                                val raw = resp.body?.bytes() ?: ByteArray(0)
                                Triple(resp.isSuccessful, resp.code, raw.toString(StandardCharsets.UTF_8))
                            }
                        }.getOrElse { Triple(false, 0, it.localizedMessage ?: "error") }
                        lastRegStatus = code
                        if (code == 429 || code == 503) {
                            return null to "RATE_LIMIT"
                        }
                        if (ok) {
                            acceptedNick = cand
                            break
                        }
                        if (errText.contains("DIRTY_NAME", ignoreCase = true) || code == 400) {
                            hitDirty = true
                        }
                    }
                    if (acceptedNick != null) break
                }
                if (acceptedNick != null || !hitDirty) break
            }

            if (acceptedNick == null) {
                return null to "MajorRegister HTTP $lastRegStatus"
            }

            // [4/6] MajorLogin (+ ChooseRegion alias retry + 2nd MajorLogin matching main.py lines 3980-4021)
            val regHardwareProfile = WorkspaceDataRepository.pickDiverseDeviceSpec(
                seedKey = finalUid,
                deviceId = loginAdId,
                clientIp = clientIp,
                preferredModel = if (reg == "IND") "SM-A155F" else "HONOR LGN-LX2"
            )
            val utcTimeStr = currentServerUtcString(client)
            val (encLogin, _) = GarenaPacketCodec.buildLoginAndDataPayloads(
                accessToken = accessToken,
                openId = openId,
                gameVersion = ver.remoteVersion,
                langCode = langCode,
                region = reg,
                clientIp = clientIp,
                deviceId = loginAdId,
                vercfgSign = ver.vercfgSign,
                deviceProfile = regHardwareProfile,
                serverTimeStrUtc = utcTimeStr
            )
            val majorLoginTargets = listOf(majorLoginUrl, "https://loginbp.ppmainecoonghj.com/MajorLogin").distinct()
            var outcome1 = MajorLoginOutcome()
            for (targetLoginUrl in majorLoginTargets) {
                outcome1 = executeMajorLogin(
                    client = client,
                    url = targetLoginUrl,
                    releaseVersion = ver.releaseVersion,
                    ua = ua,
                    accessToken = accessToken,
                    overrides = overrides,
                    payload = encLogin
                )
                if (outcome1.banReason != null) {
                    return null to "BANNED:${outcome1.banReason}"
                }
                if (outcome1.parsed != null) break
                outcome1 = executeMajorLogin(
                    client = client,
                    url = targetLoginUrl,
                    releaseVersion = ver.releaseVersion,
                    ua = UNITY_PLAYER_UA,
                    accessToken = accessToken,
                    overrides = overrides,
                    payload = encLogin,
                    useFormContentType = true
                )
                if (outcome1.banReason != null) {
                    return null to "BANNED:${outcome1.banReason}"
                }
                if (outcome1.parsed != null) break
            }
            var parsed = outcome1.parsed ?: return null to "MajorLogin HTTP ${outcome1.httpCode}"

            if (parsed.url.isNullOrBlank()) {
                val aliases = if (reg == "IND") listOf("IND", "IN") else listOf(reg)
                val chooseTargets = listOf(chooseRegionUrl, "https://loginbp.ppmainecoonghj.com/ChooseRegion").distinct()
                var chosen = false
                for (chUrl in chooseTargets) {
                    for (regTry in aliases) {
                        val chooseReq = Request.Builder()
                            .url(chUrl)
                            .header("Accept", "*/*")
                            .header("Accept-Encoding", "deflate, gzip")
                            .header("Authorization", "Bearer ${parsed.jwt}")
                            .header("ReleaseVersion", ver.releaseVersion)
                            .header("User-Agent", ua)
                            .header("X-GA", "v1 1")
                            .header("X-GA-SV", effectiveGaSv)
                            .header("X-Unity-Version", overrides.unityVersion)
                            .post(GarenaPacketCodec.buildChooseRegionPayload(regTry).toRequestBody(octetMedia))
                            .build()
                        val code = runCatching { executeDirect(client, chooseReq) { it.code } }.getOrDefault(0)
                        if (code == 200) {
                            chosen = true
                            break
                        }
                    }
                    if (chosen) break
                }
                if (!chosen) {
                    return null to "ChooseRegion failed"
                }
                runCatching { Thread.sleep(300L) }

                var outcome2 = MajorLoginOutcome()
                for (targetLoginUrl in majorLoginTargets) {
                    outcome2 = executeMajorLogin(
                        client = client,
                        url = targetLoginUrl,
                        releaseVersion = ver.releaseVersion,
                        ua = ua,
                        accessToken = accessToken,
                        overrides = overrides,
                        payload = encLogin
                    )
                    if (outcome2.banReason != null) {
                        return null to "BANNED:${outcome2.banReason}"
                    }
                    if (outcome2.parsed != null) break
                }
                val p2 = outcome2.parsed ?: return null to "2nd MajorLogin failed"
                parsed = p2.copy(
                    accountId = p2.accountId ?: parsed.accountId,
                    jwt = p2.jwt.ifBlank { parsed.jwt },
                    aesKeyBytes = p2.aesKeyBytes ?: parsed.aesKeyBytes,
                    aesIvBytes = p2.aesIvBytes ?: parsed.aesIvBytes,
                    serverTime = p2.serverTime ?: parsed.serverTime
                )
            }

            // [5/6] GetLoginData (multi-host fallback + graceful retention of MajorLogin UID/JWT)
            val rawSurl = parsed.url.orEmpty().trim()
            val normalizedSurl = when {
                rawSurl.isBlank() -> resolveClanUrlForRegion(reg)
                rawSurl.startsWith("http://") || rawSurl.startsWith("https://") -> rawSurl
                else -> "https://$rawSurl"
            }.trimEnd('/')

            val clientBaseCandidates = listOf(
                normalizedSurl,
                resolveClanUrlForRegion(reg),
                resolveClanFallbackUrlForRegion(reg)
            ).filter { it.startsWith("http") }.distinct()

            var loginData: GetLoginDataParsed? = null
            var resolvedClientBase = normalizedSurl
            for (candBase in clientBaseCandidates) {
                val res = executeGetLoginData(
                    client = client,
                    url = "$candBase/GetLoginData",
                    jwt = parsed.jwt,
                    releaseVersion = ver.releaseVersion,
                    ua = ua,
                    overrides = overrides,
                    payload = encLogin
                )
                if (res != null) {
                    loginData = res
                    resolvedClientBase = candBase
                    break
                }
            }

            val resolvedId = loginData?.accountId
                ?: parsed.accountId
                ?: extractAccountIdFromJwt(parsed.jwt)
                ?: finalUid.toLongOrNull()
                ?: return null to "Missing account_id"

            if (loginData == null) {
                onLog("  ⚠ [5/6 GetLoginData] Soft miss — keeping verified MajorLogin UID $resolvedId ($acceptedNick).", LogSeverity.WARNING)
            }

            // [6/6] Auto Homor, Auto Banner, Auto Bio (matching main.py Phase 1)
            val hmOk = if (overrides.enableHomorSkill && parsed.jwt.isNotBlank()) {
                initHomorRoles(client, resolvedClientBase, parsed.jwt, ver.releaseVersion, overrides)
            } else {
                false
            }
            val bnOk = if (overrides.enableAutoBanner && parsed.jwt.isNotBlank()) {
                applyAutoBanner(client, resolvedClientBase, parsed.jwt, ver.releaseVersion)
            } else {
                false
            }
            val bioOk = if (overrides.enableAutoBio && parsed.jwt.isNotBlank()) {
                applyAutoBio(client, resolvedClientBase, parsed.jwt, ver.releaseVersion, overrides)
            } else {
                false
            }

            val finalNick = loginData?.nickname?.takeIf { it.isNotBlank() } ?: acceptedNick
            val resolvedLevel = loginData?.level ?: 2
            val funcAddr = loginData?.functionalAddr ?: if (reg == "IND") "202.181.78.200:39699" else "202.81.106.94:39699"
            val infoAddr = loginData?.informationalAddr ?: if (reg == "IND") "202.181.78.208:39801" else "202.81.106.13:39801"

            val resultAccount = BotAccount(
                uid = finalUid,
                password = password,
                accountId = resolvedId.toString(),
                name = finalNick,
                region = reg,
                server = if (reg == "IND") "INDIA" else "BANGLADESH",
                level = resolvedLevel,
                ip = clientIp,
                deviceId = tokenDevId,
                jwtToken = parsed.jwt,
                clanId = if (guildId.isBlank() || guildId == "0") "0" else guildId,
                functionalAddr = funcAddr,
                informationalAddr = infoAddr,
                serverUrl = resolvedClientBase,
                accessToken = accessToken,
                aesAkHex = parsed.aesKeyBytes?.let { CryptoUtils.bytesToHex(it) }.orEmpty(),
                ivIHex = parsed.aesIvBytes?.let { CryptoUtils.bytesToHex(it) }.orEmpty(),
                serverTime = parsed.serverTime ?: (syncedNowMs() / 1000L),
                bio = overrides.defaultBio,
                sourceLabel = "LIVE-REG"
            )

            RegisteredGuestOutcome(
                account = resultAccount,
                bioOk = bioOk,
                bannerOk = bnOk,
                homorOk = hmOk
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
        ua: String,
        accessToken: String,
        overrides: VaultRuntimeOverrides,
        payload: ByteArray,
        useFormContentType: Boolean = false
    ): MajorLoginOutcome {
        val mediaType = (if (useFormContentType) "application/x-www-form-urlencoded" else "application/octet-stream").toMediaType()
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "deflate, gzip")
            .header("User-Agent", ua)
            .header("ReleaseVersion", releaseVersion)
            .header("X-GA", "v1 1")
            .header("X-GA-SV", resolveGaSv(overrides))
            .header("X-Unity-Version", overrides.unityVersion)
        if (accessToken.isNotBlank()) {
            builder.header("Authorization", "Bearer $accessToken")
        }
        val loginReq = builder.post(payload.toRequestBody(mediaType)).build()

        return runCatching {
            executeDirect(client, loginReq) { resp ->
                val body = resp.body?.bytes() ?: ByteArray(0)
                val ban = ProtoWireCodec.detectMajorLoginBan(body)
                if (ban != null) {
                    return@executeDirect MajorLoginOutcome(parsed = null, banReason = ban, httpCode = resp.code)
                }
                if (!resp.isSuccessful || body.size <= 32) {
                    return@executeDirect MajorLoginOutcome(parsed = null, banReason = null, httpCode = resp.code)
                }
                MajorLoginOutcome(parsed = ProtoWireCodec.extractMajorLogin(body), banReason = null, httpCode = resp.code)
            }
        }.getOrElse { MajorLoginOutcome(parsed = null, banReason = null, httpCode = 0) }
    }

    private fun executeGetLoginData(
        client: OkHttpClient,
        url: String,
        jwt: String,
        releaseVersion: String,
        ua: String,
        overrides: VaultRuntimeOverrides,
        payload: ByteArray,
        useFormContentType: Boolean = false
    ): GetLoginDataParsed? {
        val mediaType = (if (useFormContentType) "application/x-www-form-urlencoded" else "application/octet-stream").toMediaType()
        val req = Request.Builder()
            .url(url)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "deflate, gzip")
            .header("Authorization", "Bearer $jwt")
            .header("ReleaseVersion", releaseVersion)
            .header("User-Agent", ua)
            .header("X-GA", "v1 1")
            .header("X-GA-SV", resolveGaSv(overrides))
            .header("X-Unity-Version", overrides.unityVersion)
            .post(payload.toRequestBody(mediaType))
            .build()

        return runCatching {
            executeDirect(client, req) { resp ->
                if (!resp.isSuccessful) return@executeDirect null
                val body = resp.body?.bytes() ?: return@executeDirect null
                ProtoWireCodec.extractGetLoginData(body)
            }
        }.getOrNull()
    }

    private fun applyAutoBanner(
        client: OkHttpClient,
        clientBase: String,
        jwt: String,
        releaseVersion: String
    ): Boolean {
        val cleanBase = clientBase.trimEnd('/')
        if (!cleanBase.startsWith("http") || jwt.isBlank()) return false
        val formOctMedia = "application/x-www-form-urlencoded".toMediaType()
        val ua = "UnityPlayer/2022.3.47f1 (UnityWebRequest/1.0, libcurl/8.5.0-DEV)"

        val ok1 = runCatching {
            val req = Request.Builder()
                .url("$cleanBase/ClaimAvatarProficiencyAward")
                .header("Authorization", "Bearer $jwt")
                .header("X-GA", "v1 1")
                .header("Accept-Encoding", "deflate, gzip")
                .header("ReleaseVersion", releaseVersion)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .header("X-Unity-Version", "2022.3.47f1")
                .post(GarenaPacketCodec.CLAIM_AVATAR_BYTES.toRequestBody(formOctMedia))
                .build()
            executeDirect(client, req) { it.isSuccessful }
        }.getOrDefault(false)

        val ok2 = runCatching {
            val req = Request.Builder()
                .url("$cleanBase/ChooseHeadPic")
                .header("Authorization", "Bearer $jwt")
                .header("X-GA", "v1 1")
                .header("Accept-Encoding", "deflate, gzip")
                .header("ReleaseVersion", releaseVersion)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .header("X-Unity-Version", "2022.3.47f1")
                .post(GarenaPacketCodec.CHOOSE_HEAD_PIC_BYTES.toRequestBody(formOctMedia))
                .build()
            executeDirect(client, req) { it.isSuccessful }
        }.getOrDefault(false)

        return ok1 || ok2
    }

    private fun applyAutoBio(
        client: OkHttpClient,
        clientBase: String,
        jwt: String,
        releaseVersion: String,
        overrides: VaultRuntimeOverrides
    ): Boolean {
        val cleanBase = clientBase.trimEnd('/')
        if (!cleanBase.startsWith("http") || jwt.isBlank()) return false
        val formOctMedia = "application/x-www-form-urlencoded".toMediaType()
        val payload = GarenaPacketCodec.buildUpdateSocialBioPayload(overrides.defaultBio)
        return runCatching {
            val req = Request.Builder()
                .url("$cleanBase/UpdateSocialBasicInfo")
                .header("Authorization", "Bearer $jwt")
                .header("X-GA", "v1 1")
                .header("X-GA-SV", resolveGaSv(overrides))
                .header("Accept-Encoding", "deflate, gzip")
                .header("ReleaseVersion", releaseVersion)
                .header("User-Agent", "UnityPlayer/2018.4.12f1 (UnityWebRequest/1.0, libcurl/8.5.0-DEV)")
                .header("Accept", "*/*")
                .header("X-Unity-Version", "2018.4.12f1")
                .post(payload.toRequestBody(formOctMedia))
                .build()
            executeDirect(client, req) { it.isSuccessful }
        }.getOrDefault(false)
    }

    private fun joinClanViaFallbackApi(
        client: OkHttpClient,
        uid: String,
        password: String,
        guildId: String,
        region: String,
        overrides: VaultRuntimeOverrides
    ): ExternalClanApiResult {
        val baseApi = overrides.clanJoinApiUrl.trim().takeIf { it.startsWith("http") }
            ?: return ExternalClanApiResult.DEAD_ENDPOINT
        val apiClient = client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        repeat(3) { attempt ->
            var deadEndpoint = false
            val ok = runCatching {
                val url = "$baseApi?uid=${java.net.URLEncoder.encode(uid, "UTF-8")}" +
                    "&pass=${java.net.URLEncoder.encode(password, "UTF-8")}" +
                    "&clan_id=${java.net.URLEncoder.encode(guildId, "UTF-8")}" +
                    "&region=${java.net.URLEncoder.encode(region.uppercase(), "UTF-8")}"
                val req = Request.Builder().url(url).get().build()
                executeDirect(apiClient, req) { resp ->
                    if (resp.code == 404 || resp.code == 410) {
                        deadEndpoint = true
                        return@executeDirect false
                    }
                    if (!resp.isSuccessful) return@executeDirect false
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    obj.optBoolean("success", false)
                }
            }.getOrDefault(false)
            if (deadEndpoint) return ExternalClanApiResult.DEAD_ENDPOINT
            if (ok) return ExternalClanApiResult.JOINED
            if (attempt < 2) runCatching { Thread.sleep(1200L) }
        }
        return ExternalClanApiResult.FAILED
    }

    /**
     * Exact RequestJoinClan matching br_engine.py:2933-2980:
     * Uses account serverUrl / JWT region -> _get_region_url + 2018.4.12f1 Unity headers.
     */
    private fun sendRequestJoinClan(
        client: OkHttpClient,
        jwt: String,
        fallbackRegion: String,
        guildId: String,
        releaseVersion: String,
        overrides: VaultRuntimeOverrides,
        serverUrl: String = ""
    ): DirectClanJoinResult {
        val gidNum = guildId.toLongOrNull() ?: return DirectClanJoinResult.FAILED
        val jwtRegion = extractRegionFromJwt(jwt) ?: fallbackRegion
        val overrideBase = overrides.urlJoinClan.substringBeforeLast("/RequestJoinClan").trimEnd('/')
        val candidateBases = listOf(
            serverUrl.trimEnd('/'),
            resolveClanUrlForRegion(jwtRegion),
            resolveClanFallbackUrlForRegion(jwtRegion),
            overrideBase
        ).filter { it.startsWith("http") }.distinct()

        val payload = GarenaPacketCodec.buildRequestJoinClanPayload(gidNum)
        val octMedia = "application/octet-stream".toMediaType()

        for (baseUrl in candidateBases) {
            val targetUrl = "$baseUrl/RequestJoinClan"
            val res = runCatching {
                val req = Request.Builder()
                    .url(targetUrl)
                    .header("Expect", "100-continue")
                    .header("Authorization", "Bearer $jwt")
                    .header("X-Unity-Version", "2018.4.12f1")
                    .header("X-GA", "v1 1")
                    .header("X-GA-SV", resolveGaSv(overrides))
                    .header("ReleaseVersion", releaseVersion)
                    .header("User-Agent", UNITY_PLAYER_UA)
                    .header("Connection", "Keep-Alive")
                    .header("Accept-Encoding", "gzip")
                    .post(payload.toRequestBody(octMedia))
                    .build()
                executeDirect(client, req) { resp ->
                    val rawBytes = resp.body?.bytes() ?: ByteArray(0)
                    val ban = ProtoWireCodec.detectMajorLoginBan(rawBytes)
                    val text = rawBytes.toString(StandardCharsets.UTF_8)
                    when {
                        ban != null -> DirectClanJoinResult.BANNED
                        resp.code == 200 -> DirectClanJoinResult.JOINED
                        text.contains("ALREADY_IN", ignoreCase = true) -> DirectClanJoinResult.ALREADY_IN
                        else -> DirectClanJoinResult.FAILED
                    }
                }
            }.getOrDefault(DirectClanJoinResult.FAILED)
            if (res != DirectClanJoinResult.FAILED) return res
        }
        return DirectClanJoinResult.FAILED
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
            val baseUrl = acc.serverUrl.ifBlank { resolveClanUrlForRegion(acc.region) }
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
                .header("Accept-Encoding", "deflate, gzip")
                .header("ReleaseVersion", releaseVersion)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .header("X-Unity-Version", homorUnity)
                .post(GarenaPacketCodec.buildGiveNewbieRolesPayload().toRequestBody(formOctMedia))
                .build()
            executeDirect(client, req) { it.isSuccessful }
        }.getOrDefault(false)

        runCatching { Thread.sleep(300L) }

        val ok2 = runCatching {
            val req = Request.Builder()
                .url("$cleanBase/SelectPresetLoadout")
                .header("Authorization", "Bearer $jwt")
                .header("X-GA", "v1 1")
                .header("Accept-Encoding", "deflate, gzip")
                .header("ReleaseVersion", releaseVersion)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .header("X-Unity-Version", homorUnity)
                .post(GarenaPacketCodec.buildSelectPresetLoadoutPayload(overrides.homorSkillId).toRequestBody(formOctMedia))
                .build()
            executeDirect(client, req) { it.isSuccessful }
        }.getOrDefault(false)

        return ok1 || ok2
    }

    private fun bypassTimingJitterMs(baseMs: Long, spreadMs: Long, overrides: VaultRuntimeOverrides): Long {
        if (!overrides.safePlayMode || !overrides.bypassTimingJitter) return baseMs
        val delta = random.nextInt((spreadMs * 2L).toInt().coerceAtLeast(2)).toLong() - spreadMs
        return (baseMs + delta).coerceAtLeast(50L)
    }

    private fun bypassHelloDelayMs(overrides: VaultRuntimeOverrides): Long {
        if (!overrides.safePlayMode || !overrides.bypassHelloDelay) return 0L
        return (10 + random.nextInt(90)).toLong()
    }

    private fun bypassKaJitterMs(baseMs: Long, overrides: VaultRuntimeOverrides): Long {
        if (!overrides.safePlayMode || !overrides.bypassKaJitter) return baseMs
        val delta = random.nextInt(1300).toLong() - 500L
        return (baseMs + delta).coerceAtLeast(1500L)
    }

    private fun buildOAuthUserAgent(region: String, remoteVer: String, overrides: VaultRuntimeOverrides): String {
        if (overrides.customUserAgent.isNotBlank()) return overrides.customUserAgent
        val appVer = remoteVer.ifBlank { "1.134.14" }
        val reg = region.uppercase()
        return if (reg == "IND" || reg == "IN") {
            val models = listOf("SM-A155F", "SM-S918B", "OnePlus 11", "Xiaomi 13 Pro")
            val dev = models[random.nextInt(models.size)]
            "GarenaMSDK/4.0.44($dev ;Android 14;hi;IND;app $appVer 2019118525;)"
        } else {
            "GarenaMSDK/4.0.44(HONOR LGN-LX2 ;Android 15;bn;BD;app $appVer 2019118525;)"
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

    private fun randomMixedAlphaNum(len: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        return buildString(len) { repeat(len) { append(chars[random.nextInt(chars.length)]) } }
    }

    companion object {
        const val DALVIK_USER_AGENT =
            "Dalvik/2.1.0 (Linux; U; Android 12; SM-G998B Build/SP1A.210812.016)"
        const val UNITY_PLAYER_UA =
            "UnityPlayer/2018.4.12f1 (UnityWebRequest/1.0, libcurl/8.5.0-DEV)"

        fun wrapAngleRad(angle: Double): Double {
            val twoPi = 2.0 * Math.PI
            return ((angle + Math.PI) % twoPi + twoPi) % twoPi - Math.PI
        }

        fun resolveGuestRegisterUrls(verApiBase: String, overrides: VaultRuntimeOverrides): List<String> {
            val cleanBase = verApiBase.trimEnd('/').ifBlank { "https://100067.connect.garena.com" }
            val defaultV2 = VaultRuntimeOverrides().urlGuestRegister
            val v2FromBase = "$cleanBase/api/v2/oauth/guest:register"
            val mirrorV2 = "https://ffmconnect.ppmainecoonghj.com/api/v2/oauth/guest:register"
            return buildList {
                if (overrides.urlGuestRegister.startsWith("http") &&
                    overrides.urlGuestRegister != defaultV2 &&
                    !overrides.urlGuestRegister.endsWith("/oauth/guest/register")
                ) {
                    add(overrides.urlGuestRegister.trimEnd('/'))
                }
                add(v2FromBase)
                add(defaultV2)
                add(mirrorV2)
            }.distinct()
        }

        fun resolveTokenGrantUrls(verApiBase: String, overrides: VaultRuntimeOverrides): Triple<String, String, String> {
            val cleanBase = verApiBase.trimEnd('/').ifBlank { "https://100067.connect.garena.com" }
            val defaults = VaultRuntimeOverrides()
            val v2FromBase = "$cleanBase/api/v2/oauth/guest/token:grant"
            val primary = if (overrides.urlTokenGrant.startsWith("http") && overrides.urlTokenGrant != defaults.urlTokenGrant) {
                overrides.urlTokenGrant.trimEnd('/')
            } else {
                v2FromBase
            }
            val legacy = overrides.urlTokenGrantLegacy.takeIf { it.startsWith("http") }
                ?: "$cleanBase/oauth/guest/token/grant"
            return Triple(primary, v2FromBase, legacy)
        }

        fun resolveMajorUrl(
            verMajorBase: String,
            overrideUrl: String,
            defaultOverrideUrl: String,
            endpointPath: String
        ): String {
            return if (overrideUrl.startsWith("http") && overrideUrl != defaultOverrideUrl) {
                overrideUrl.trimEnd('/')
            } else {
                "${verMajorBase.trimEnd('/').ifBlank { "https://loginbp.ppmainecoonghj.com" }}/$endpointPath"
            }
        }

        fun parseGuestRegisterJson(body: String): Pair<String?, String?> {
            val trimmed = body.trim()
            if (!trimmed.startsWith("{")) {
                return null to "guest:register non-JSON response"
            }
            return runCatching {
                val root = com.google.gson.JsonParser.parseString(trimmed)
                if (!root.isJsonObject) return@runCatching null to "guest:register non-JSON response"
                val obj = root.asJsonObject
                val code = obj.get("code")?.takeIf { it.isJsonPrimitive }?.asInt
                    ?: obj.get("errno")?.takeIf { it.isJsonPrimitive }?.asInt
                    ?: 0
                if (code != 0) {
                    return null to "guest:register rejected (code=$code)"
                }
                val dataObj = obj.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
                val dataUid = dataObj?.get("uid")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
                val topUid = obj.get("uid")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
                val uid = dataUid?.takeIf { it.isNotBlank() && it != "0" }
                    ?: topUid?.takeIf { it.isNotBlank() && it != "0" }
                if (uid.isNullOrBlank()) {
                    null to "guest:register empty uid"
                } else {
                    uid to null
                }
            }.getOrElse { null to "guest:register parse error" }
        }

        fun parseTokenGrantJson(body: String): Triple<String, String, String?> {
            val trimmed = body.trim()
            if (!trimmed.startsWith("{")) {
                return Triple("", "", "token:grant non-JSON response")
            }
            return runCatching {
                val root = com.google.gson.JsonParser.parseString(trimmed)
                if (!root.isJsonObject) return@runCatching Triple("", "", "token:grant non-JSON response")
                val obj = root.asJsonObject
                val code = obj.get("code")?.takeIf { it.isJsonPrimitive }?.asLong
                    ?: obj.get("error_code")?.takeIf { it.isJsonPrimitive }?.asLong
                    ?: obj.get("errno")?.takeIf { it.isJsonPrimitive }?.asLong
                    ?: 0L
                val msg = (
                    obj.get("error_message")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: obj.get("msg")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: ""
                    ).lowercase()
                val banCodes = setOf(1013L, 1014L, 1015L, 10013L, 10014L, 10015L, 4026531857L)
                val banWords = listOf("ban", "suspend", "frozen", "freeze", "terminated", "blocked", "disabled", "restricted")
                if (code in banCodes || banWords.any { msg.contains(it) }) {
                    return Triple("", "", "BANNED:token:grant code=$code")
                }
                val data = obj.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: obj
                val at = (data.get("access_token")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: obj.get("access_token")?.takeIf { it.isJsonPrimitive }?.asString).orEmpty()
                val oid = (data.get("open_id")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: obj.get("open_id")?.takeIf { it.isJsonPrimitive }?.asString).orEmpty()
                if (at.isNotBlank() && oid.isNotBlank()) {
                    return Triple(at, oid, null)
                }
                if (code != 0L) {
                    return Triple("", "", "token:grant rejected (code=$code)")
                }
                Triple("", "", "token:grant empty token")
            }.getOrElse { Triple("", "", "token:grant parse error") }
        }

        fun isJwtExpiredOrNearExpiry(jwt: String, bufferSec: Long = 120L): Boolean {
            if (jwt.isBlank()) return true
            return runCatching {
                val part = jwt.split(".").getOrNull(1) ?: return@runCatching true
                val padded = part + "=".repeat((4 - (part.length % 4)) % 4)
                val decoded = try {
                    Base64.decode(padded, Base64.URL_SAFE)
                } catch (_: Throwable) {
                    @Suppress("NewApi")
                    java.util.Base64.getUrlDecoder().decode(padded)
                }
                val parsed = com.google.gson.JsonParser.parseString(String(decoded, StandardCharsets.UTF_8))
                if (!parsed.isJsonObject) return@runCatching true
                val exp = parsed.asJsonObject.get("exp")?.takeIf { it.isJsonPrimitive }?.asLong ?: return@runCatching false
                exp <= (System.currentTimeMillis() / 1000L) + bufferSec
            }.getOrDefault(false)
        }

        fun extractRegionFromJwt(jwt: String): String? {
            return runCatching {
                val part = jwt.split(".").getOrNull(1) ?: return@runCatching null
                val padded = part + "=".repeat((4 - (part.length % 4)) % 4)
                val decoded = try {
                    Base64.decode(padded, Base64.URL_SAFE)
                } catch (_: Throwable) {
                    @Suppress("NewApi")
                    java.util.Base64.getUrlDecoder().decode(padded)
                }
                val parsed = com.google.gson.JsonParser.parseString(String(decoded, StandardCharsets.UTF_8))
                if (!parsed.isJsonObject) return@runCatching null
                val json = parsed.asJsonObject
                val lockReg = json.get("lock_region")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                val notiReg = json.get("noti_region")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                val reg = lockReg.ifBlank { notiReg }.uppercase()
                reg.takeIf { it.isNotEmpty() }
            }.getOrNull()
        }

        fun resolveClanUrlForRegion(region: String): String {
            return when (region.trim().uppercase()) {
                "IND", "IN" -> "https://client.ind.freefiremobile.com"
                "BR", "US", "NA" -> "https://client.us.freefiremobile.com"
                else -> "https://clientbp.ppmainecoonghj.com"
            }
        }

        fun resolveClanFallbackUrlForRegion(region: String): String {
            return when (region.trim().uppercase()) {
                "IND", "IN" -> "https://clientbp.freefireind.in"
                "BR", "US", "NA" -> "https://client.us.freefiremobile.com"
                else -> "https://clientbp.ppmainecoonghj.com"
            }
        }
    }
}
