/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.network

import android.util.Log
import app.morphe.manager.util.LOG_TAG
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Dns
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

enum class DohProvider(val label: String, val jsonEndpoint: String?) {
    SYSTEM("System default", null),
    CLOUDFLARE("Cloudflare (1.1.1.1)", "https://cloudflare-dns.com/dns-query"),
    GOOGLE("Google (8.8.8.8)", "https://dns.google/resolve"),
    QUAD9("Quad9 (9.9.9.9)", "https://dns.quad9.net:5053/dns-query"),
    ADGUARD("AdGuard DNS", "https://dns.adguard-dns.com/resolve")
}

enum class ProxyMode(val label: String) {
    NONE("Disabled"),
    HTTP("HTTP Proxy"),
    SOCKS("SOCKS5 Proxy")
}

/**
 * Lock-free in-memory mirror of PatchBox's DoH & Proxy preferences so OkHttp's `Dns` and
 * `ProxySelector` hooks never block on DataStore or cause DI cycles.
 */
object LiveNetworkConfig {
    @Volatile var dohProvider: DohProvider = DohProvider.SYSTEM
    @Volatile var proxyMode: ProxyMode = ProxyMode.NONE
    @Volatile var proxyHost: String = ""
    @Volatile var proxyPort: Int = 8080

    fun apply(
        doh: DohProvider,
        mode: ProxyMode,
        host: String,
        port: Int
    ) {
        dohProvider = doh
        proxyMode = mode
        proxyHost = host.trim()
        proxyPort = port.coerceIn(1, 65535)
    }

    fun currentProxy(): Proxy? {
        val mode = proxyMode
        val host = proxyHost
        if (mode == ProxyMode.NONE || host.isBlank()) return null
        val type = when (mode) {
            ProxyMode.HTTP -> Proxy.Type.HTTP
            ProxyMode.SOCKS -> Proxy.Type.SOCKS
            ProxyMode.NONE -> return null
        }
        return runCatching { Proxy(type, InetSocketAddress(host, proxyPort)) }.getOrNull()
    }
}

@Serializable
private data class DohAnswer(
    val type: Int = 0,
    val data: String = "",
    val TTL: Long = 120L
)

@Serializable
private data class DohJsonResponse(
    val Status: Int = -1,
    val Answer: List<DohAnswer> = emptyList()
)

private data class CachedDnsEntry(
    val addresses: List<InetAddress>,
    val expiresAtMs: Long
)

/**
 * Dynamic DNS-over-HTTPS (JSON API) resolver backed by `HttpURLConnection` so lookups never
 * recurse back into OkHttp. Falls back gracefully to system DNS when offline or when `SYSTEM`
 * is selected, and avoids IPv6 stalls by preferring IPv4 answers.
 */
class DynamicDohDns(private val json: Json) : Dns {
    private val cache = ConcurrentHashMap<String, CachedDnsEntry>()
    private val dohHosts = setOf(
        "cloudflare-dns.com",
        "dns.google",
        "dns.quad9.net",
        "dns.adguard-dns.com"
    )

    override fun lookup(hostname: String): List<InetAddress> {
        val provider = LiveNetworkConfig.dohProvider
        val endpoint = provider.jsonEndpoint
        if (endpoint == null || hostname.lowercase() in dohHosts || isIpLiteral(hostname)) {
            return systemLookup(hostname)
        }

        val key = "${provider.name}:$hostname"
        val now = System.currentTimeMillis()
        cache[key]?.takeIf { it.expiresAtMs > now && it.addresses.isNotEmpty() }?.let {
            return it.addresses
        }

        val dohAddresses = runCatching { queryDohJson(endpoint, hostname) }
            .onFailure { Log.w(LOG_TAG, "DoH lookup failed for $hostname via ${provider.name}, falling back", it) }
            .getOrNull()

        if (!dohAddresses.isNullOrEmpty()) {
            val preferred = dohAddresses.filterIsInstance<Inet4Address>().ifEmpty { dohAddresses }
            cache[key] = CachedDnsEntry(preferred, now + 180_000L)
            return preferred
        }

        return systemLookup(hostname)
    }

    private fun queryDohJson(endpoint: String, hostname: String): List<InetAddress> {
        val encoded = URLEncoder.encode(hostname, "UTF-8")
        val url = URI("$endpoint?name=$encoded&type=A").toURL()
        val proxy = LiveNetworkConfig.currentProxy()
        val conn = (if (proxy != null) url.openConnection(proxy) else url.openConnection()) as HttpURLConnection
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            conn.setRequestProperty("Accept", "application/dns-json")
            if (conn.responseCode !in 200..299) {
                throw IOException("DoH HTTP ${conn.responseCode}")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val parsed = json.decodeFromString<DohJsonResponse>(body)
            if (parsed.Status != 0) return emptyList()
            parsed.Answer
                .filter { it.type == 1 && it.data.isNotBlank() }
                .mapNotNull { runCatching { InetAddress.getByName(it.data) }.getOrNull() }
        } finally {
            conn.disconnect()
        }
    }

    private fun systemLookup(hostname: String): List<InetAddress> {
        val addresses = try {
            Dns.SYSTEM.lookup(hostname)
        } catch (e: SecurityException) {
            throw UnknownHostException(hostname).apply { initCause(e) }
        }
        val ipv4 = addresses.filterIsInstance<Inet4Address>()
        return ipv4.ifEmpty { addresses }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        return host.all { it.isDigit() || it == '.' }
    }
}

/** Dynamic HTTP/SOCKS5 proxy selector controlled by [LiveNetworkConfig]. */
class DynamicProxySelector : ProxySelector() {
    override fun select(uri: URI?): List<Proxy> {
        val host = uri?.host?.lowercase().orEmpty()
        // Never proxy loopback / local Wi-Fi share addresses
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") {
            return listOf(Proxy.NO_PROXY)
        }
        val proxy = LiveNetworkConfig.currentProxy()
        return listOf(proxy ?: Proxy.NO_PROXY)
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
        Log.w(LOG_TAG, "Proxy connection failed for $uri via $sa", ioe)
    }
}
