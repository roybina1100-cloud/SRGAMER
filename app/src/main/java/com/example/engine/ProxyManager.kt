package com.example.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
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
        val clean = raw.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .removePrefix("socks5://")
        val parts = clean.split(":")
        if (parts.size != 2) return null
        val host = parts[0].trim()
        val port = parts[1].trim().toIntOrNull() ?: return null
        if (host.isBlank() || port !in 1..65535) return null
        val type = if (raw.trim().startsWith("socks", ignoreCase = true)) {
            Proxy.Type.SOCKS
        } else {
            Proxy.Type.HTTP
        }
        return ProxyNode(host = host, port = port, regionLabel = "CUSTOM", type = type)
    }

    suspend fun resolveWorkingProxy(
        mode: String,
        customProxyRaw: String,
        onLog: ((String, LogSeverity) -> Unit)? = null
    ): ProxyNode = withContext(Dispatchers.IO) {
        when (mode.uppercase()) {
            "DIRECT" -> {
                onLog?.invoke("🌐 Proxy Routing: DIRECT (Local Gateway)", LogSeverity.INFO)
                return@withContext ProxyNode("direct", 0, "LOCAL", Proxy.Type.DIRECT, latencyMs = 1L, healthy = true)
            }
            "CUSTOM" -> {
                val parsed = parseCustomProxy(customProxyRaw)
                if (parsed != null) {
                    val latency = measureProxyTcp(parsed.host, parsed.port)
                    if (latency >= 0L) {
                        onLog?.invoke("🛡️ Auto Proxy Active: ${parsed.displayEndpoint} (${latency}ms)", LogSeverity.SUCCESS)
                        return@withContext parsed.copy(latencyMs = latency, healthy = true)
                    }
                    onLog?.invoke("⚠️ Custom proxy ${parsed.host}:${parsed.port} unreachable; switching to Auto Pool", LogSeverity.WARNING)
                }
            }
        }

        val startIdx = rotationCursor.getAndIncrement()
        val orderedCandidates = defaultProxyPool.indices.map { offset ->
            defaultProxyPool[(startIdx + offset) % defaultProxyPool.size]
        }

        // Probe all pool nodes concurrently so the fastest healthy proxy responds in <= 1.2s
        val probed = coroutineScope {
            orderedCandidates.map { candidate ->
                async(Dispatchers.IO) {
                    val latency = measureProxyTcp(candidate.host, candidate.port)
                    if (latency in 1..2000) candidate.copy(latencyMs = latency, healthy = true) else null
                }
            }.awaitAll().filterNotNull()
        }

        val fastest = probed.minByOrNull { it.latencyMs }
        if (fastest != null) {
            onLog?.invoke("🛡️ Auto Proxy Active: ${fastest.displayEndpoint} (${fastest.latencyMs}ms)", LogSeverity.SUCCESS)
            return@withContext fastest
        }

        onLog?.invoke("⚡ Auto Proxy Failover: Direct TLS Fast-Path Active", LogSeverity.ACCENT)
        ProxyNode("direct", 0, "AUTO-DIRECT", Proxy.Type.DIRECT, latencyMs = 1L, healthy = true)
    }

    fun buildHttpClient(node: ProxyNode?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(9, TimeUnit.SECONDS)
            .writeTimeout(9, TimeUnit.SECONDS)
        if (node != null && node.type != Proxy.Type.DIRECT) {
            builder.proxy(Proxy(node.type, InetSocketAddress(node.host, node.port)))
        }
        return builder.build()
    }

    fun getPoolPreview(): List<ProxyNode> = defaultProxyPool

    private fun measureProxyTcp(host: String, port: Int): Long {
        val started = System.currentTimeMillis()
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), 1100)
                (System.currentTimeMillis() - started).coerceAtLeast(1L)
            }
        }.getOrDefault(-1L)
    }
}
