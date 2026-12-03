package com.example.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ProxyNode(
    val host: String,
    val port: Int,
    val regionLabel: String,
    val type: Proxy.Type = Proxy.Type.HTTP,
    val latencyMs: Long = -1L,
    val healthy: Boolean = false
) {
    val displayEndpoint: String
        get() = if (type == Proxy.Type.DIRECT) "DIRECT (Fast-Path)" else "$host:$port ($regionLabel)"
}

class ProxyManager {

    private val rotationCursor = AtomicInteger(0)

    private val defaultProxyPool = listOf(
        ProxyNode("103.152.112.162", 80, "IN-MUM"),
        ProxyNode("43.134.68.153", 3128, "SG-APAC"),
        ProxyNode("103.174.102.127", 80, "BD-DAC"),
        ProxyNode("47.251.122.81", 8888, "AP-EDGE"),
        ProxyNode("154.236.179.226", 1981, "GLOBAL-1")
    )

    fun parseCustomProxy(raw: String): ProxyNode? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase()
        val type = if (lower.startsWith("socks")) Proxy.Type.SOCKS else Proxy.Type.HTTP
        var clean = trimmed
            .removePrefix("http://")
            .removePrefix("https://")
            .removePrefix("socks5://")
            .removePrefix("socks4://")
            .removePrefix("socks://")
            .trim()
            .trimEnd('/')
        if (clean.contains("@")) {
            clean = clean.substringAfterLast("@")
        }
        val parts = clean.split(":")
        if (parts.size != 2) return null
        val host = parts[0].trim()
        val port = parts[1].trim().toIntOrNull() ?: return null
        if (host.isBlank() || port !in 1..65535) return null
        return ProxyNode(host = host, port = port, regionLabel = "CUSTOM", type = type)
    }

    suspend fun resolveWorkingProxy(
        mode: String,
        customProxyRaw: String,
        extraVaultProxies: List<String> = emptyList(),
        onLog: ((String, LogSeverity) -> Unit)? = null
    ): ProxyNode = withContext(Dispatchers.IO) {
        when (mode.uppercase()) {
            "DIRECT" -> {
                onLog?.invoke("🌐 Proxy Routing: DIRECT (Local Gateway)", LogSeverity.INFO)
                return@withContext ProxyNode("direct", 0, "LOCAL", Proxy.Type.DIRECT, latencyMs = 1L, healthy = true)
            }
            "CUSTOM" -> {
                val candidates = (listOf(customProxyRaw) + extraVaultProxies).mapNotNull(::parseCustomProxy)
                for (parsed in candidates) {
                    val latency = verifyProxyTunnel(parsed)
                    if (latency >= 0L) {
                        onLog?.invoke("🛡️ Custom Proxy Tunnel Verified: ${parsed.displayEndpoint} (${latency}ms)", LogSeverity.SUCCESS)
                        return@withContext parsed.copy(latencyMs = latency, healthy = true)
                    }
                    onLog?.invoke("⚠️ Custom proxy ${parsed.host}:${parsed.port} failed HTTPS CONNECT; trying fallback", LogSeverity.WARNING)
                }
            }
        }

        val customCandidates = (extraVaultProxies + listOfNotNull(customProxyRaw.takeIf { it.isNotBlank() }))
            .mapNotNull(::parseCustomProxy)
            .mapIndexed { idx, node -> node.copy(regionLabel = "VAULT-${idx + 1}") }

        val startIdx = rotationCursor.getAndIncrement()
        val poolCandidates = defaultProxyPool.indices.map { offset ->
            defaultProxyPool[(startIdx + offset) % defaultProxyPool.size]
        }

        val combined = (customCandidates + poolCandidates)
            .distinctBy { "${it.host}:${it.port}" }

        // Real HTTPS CONNECT tunnel probe on pool + vault candidates
        val verifiedStatic = probeCandidatesConcurrently(combined)
        verifiedStatic.minByOrNull { it.latencyMs }?.let { fastest ->
            onLog?.invoke("🛡️ Auto Proxy Tunnel Active: ${fastest.displayEndpoint} (${fastest.latencyMs}ms)", LogSeverity.SUCCESS)
            return@withContext fastest
        }

        // If static pool has no healthy CONNECT proxy, fetch fresh live HTTPS proxies quickly (strict timeout)
        if (mode.uppercase() == "AUTO") {
            val liveFetched = fetchLiveHttpProxyCandidates().take(12)
            if (liveFetched.isNotEmpty()) {
                val verifiedLive = probeCandidatesConcurrently(liveFetched)
                verifiedLive.minByOrNull { it.latencyMs }?.let { fastestLive ->
                    onLog?.invoke("🛡️ Live Auto Proxy Active: ${fastestLive.displayEndpoint} (${fastestLive.latencyMs}ms)", LogSeverity.SUCCESS)
                    return@withContext fastestLive
                }
            }
        }

        onLog?.invoke("⚡ Auto Proxy Failover: Direct TLS Fast-Path Active", LogSeverity.ACCENT)
        ProxyNode("direct", 0, "AUTO-DIRECT", Proxy.Type.DIRECT, latencyMs = 1L, healthy = true)
    }

    suspend fun probeEndpoints(rawEndpoints: List<String>): List<ProxyNode> = withContext(Dispatchers.IO) {
        val nodes = rawEndpoints.mapNotNull(::parseCustomProxy).distinctBy { "${it.host}:${it.port}" }.take(10)
        probeCandidatesConcurrently(nodes)
    }

    private suspend fun probeCandidatesConcurrently(candidates: List<ProxyNode>): List<ProxyNode> = coroutineScope {
        candidates.map { candidate ->
            async(Dispatchers.IO) {
                val latency = verifyProxyTunnel(candidate)
                if (latency in 1..2800) candidate.copy(latencyMs = latency, healthy = true) else null
            }
        }.awaitAll().filterNotNull()
    }

    private fun fetchLiveHttpProxyCandidates(): List<ProxyNode> {
        val feedUrl = "https://api.proxyscrape.com/v2/?request=displayproxies&protocol=http&timeout=2500&country=IN,BD,SG,ID&ssl=yes&anonymity=elite,anonymous"
        return runCatching {
            val client = OkHttpClient.Builder()
                .connectTimeout(1800, TimeUnit.MILLISECONDS)
                .readTimeout(2200, TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder().url(feedUrl).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                resp.body?.string().orEmpty()
                    .lineSequence()
                    .mapNotNull { line -> parseCustomProxy(line)?.copy(regionLabel = "LIVE-APAC") }
                    .toList()
            }
        }.getOrDefault(emptyList())
    }

    fun buildHttpClient(node: ProxyNode?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(11, TimeUnit.SECONDS)
            .writeTimeout(11, TimeUnit.SECONDS)
        if (node != null && node.type != Proxy.Type.DIRECT && node.healthy) {
            builder.proxy(Proxy(node.type, InetSocketAddress(node.host, node.port)))
        }
        return builder.build()
    }

    fun buildDirectHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(11, TimeUnit.SECONDS)
            .writeTimeout(11, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    fun getPoolPreview(): List<ProxyNode> = defaultProxyPool

    /**
     * Verifies that a proxy actually establishes a live HTTPS tunnel to Garena auth gateway
     * (rejects blind port-80 web servers that accept TCP but block CONNECT).
     */
    fun verifyProxyTunnel(node: ProxyNode): Long {
        if (node.type == Proxy.Type.DIRECT) return 1L
        val started = System.currentTimeMillis()
        return runCatching {
            Socket().use { socket ->
                socket.soTimeout = 1600
                socket.connect(InetSocketAddress(node.host, node.port), 1200)
                if (node.type == Proxy.Type.SOCKS) {
                    val out = socket.getOutputStream()
                    val inp = socket.getInputStream()
                    // SOCKS5 no-auth greeting
                    out.write(byteArrayOf(0x05, 0x01, 0x00))
                    out.flush()
                    val greet = ByteArray(2)
                    if (inp.read(greet) != 2 || greet[0].toInt() != 0x05 || greet[1].toInt() != 0x00) {
                        return@runCatching -1L
                    }
                    // SOCKS5 CONNECT to 100067.connect.garena.com:443 (ATYP=0x03 domain)
                    val target = "100067.connect.garena.com".toByteArray(StandardCharsets.US_ASCII)
                    val req = ByteArray(4 + 1 + target.size + 2)
                    req[0] = 0x05
                    req[1] = 0x01
                    req[2] = 0x00
                    req[3] = 0x03
                    req[4] = target.size.toByte()
                    System.arraycopy(target, 0, req, 5, target.size)
                    req[5 + target.size] = 0x01
                    req[6 + target.size] = 0xBB.toByte() // 443
                    out.write(req)
                    out.flush()
                    val reply = ByteArray(4)
                    if (inp.read(reply) < 2 || reply[1].toInt() != 0x00) {
                        return@runCatching -1L
                    }
                    (System.currentTimeMillis() - started).coerceAtLeast(1L)
                } else {
                    val connectReq = "CONNECT 100067.connect.garena.com:443 HTTP/1.1\r\n" +
                        "Host: 100067.connect.garena.com:443\r\n" +
                        "Proxy-Connection: Keep-Alive\r\n\r\n"
                    val out = socket.getOutputStream()
                    out.write(connectReq.toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
                    val statusLine = reader.readLine().orEmpty()
                    if (statusLine.startsWith("HTTP/1.1 200") || statusLine.startsWith("HTTP/1.0 200")) {
                        (System.currentTimeMillis() - started).coerceAtLeast(1L)
                    } else {
                        -1L
                    }
                }
            }
        }.getOrDefault(-1L)
    }
}
