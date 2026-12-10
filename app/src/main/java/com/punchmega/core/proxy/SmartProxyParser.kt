package com.punchmega.core.proxy

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/** A normalized proxy endpoint. Credentials are intentionally redacted by [toString]. */
data class ProxyEndpoint(
    val scheme: ProxyScheme,
    val host: String,
    val port: Int,
    val username: String? = null,
    val password: String? = null
) {
    init { require(host.isNotBlank() && port in 1..65535) }
    val normalizedKey: String
        get() = listOf(scheme.name.lowercase(Locale.ROOT), host.lowercase(Locale.ROOT), port, username.orEmpty(), password.orEmpty()).joinToString("|")
    override fun toString(): String = "${scheme.name.lowercase(Locale.ROOT)}://$host:$port${if (username != null) " (authenticated)" else ""}"
}

enum class ProxyScheme { HTTP, HTTPS, SOCKS4, SOCKS5 }

data class ParsedProxyConfig(
    val proxies: List<ProxyEndpoint>,
    val feedUrls: List<String>,
    val feedLines: List<String>
)

/** Parser for inline proxies and MEGABasterd-style proxy-feed configuration lines. */
object SmartProxyParser {
    private const val FEED_MARKER = "#PROXY_LIST_URL"
    private val address = Regex("^\\[?([A-Za-z0-9._:-]+)]?:(\\d{1,5})$")

    fun parse(text: String): ParsedProxyConfig {
        val proxies = linkedMapOf<String, ProxyEndpoint>()
        val feeds = linkedSetOf<String>()
        val feedLines = mutableListOf<String>()

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith(FEED_MARKER, ignoreCase = true)) {
                val url = line.substring(FEED_MARKER.length).trim()
                if (url.isNotEmpty()) {
                    feeds += url
                    feedLines += raw
                }
                continue
            }
            if (line.startsWith('#')) continue
            val proxy = parseProxy(line)
            if (proxy != null) {
                proxies.putIfAbsent(proxy.normalizedKey, proxy)
                continue
            }
            if (isFeedUrl(line)) feeds += line
        }
        return ParsedProxyConfig(proxies.values.toList(), feeds.toList(), feedLines.toList())
    }

    fun parseProxy(value: String): ProxyEndpoint? {
        val text = value.trim()
        if (text.isEmpty() || text.startsWith('#')) return null

        // IP:PORT@user:password. Split only the first credential colon so base64
        // passwords containing '/', '+', '=' or further colons remain intact.
        if (!text.contains("://")) {
            val at = text.indexOf('@')
            if (at >= 0) {
                val hostPort = text.substring(0, at)
                val credentials = text.substring(at + 1)
                val addressMatch = address.matchEntire(hostPort) ?: return null
                val split = credentials.indexOf(':')
                if (split < 0) return null
                return endpoint(ProxyScheme.HTTP, addressMatch.groupValues[1], addressMatch.groupValues[2], credentials.substring(0, split), credentials.substring(split + 1))
            }
            val match = address.matchEntire(text) ?: return null
            return endpoint(ProxyScheme.HTTP, match.groupValues[1], match.groupValues[2])
        }

        val schemeText = text.substringBefore("://").lowercase(Locale.ROOT)
        val scheme = when (schemeText) {
            "http" -> ProxyScheme.HTTP
            "https" -> ProxyScheme.HTTPS
            "socks4" -> ProxyScheme.SOCKS4
            "socks5" -> ProxyScheme.SOCKS5
            else -> return null
        }
        val authorityAndPath = text.substringAfter("://")
        val at = authorityAndPath.lastIndexOf('@')
        val hostPort: String
        val username: String?
        val password: String?
        if (at >= 0) {
            // Parse credentials before trimming any slash: base64 passwords may contain '/'.
            val auth = authorityAndPath.substring(0, at)
            val colon = auth.indexOf(':')
            if (colon < 0) return null
            username = decodeComponent(auth.substring(0, colon))
            password = decodeComponent(auth.substring(colon + 1))
            hostPort = authorityAndPath.substring(at + 1).substringBefore('/')
        } else {
            username = null
            password = null
            hostPort = authorityAndPath.substringBefore('/')
        }
        val match = address.matchEntire(hostPort) ?: return null
        return endpoint(scheme, match.groupValues[1], match.groupValues[2], username, password)
    }

    private fun isFeedUrl(line: String): Boolean {
        if (!line.startsWith("http://", true) && !line.startsWith("https://", true)) return false
        return try {
            val uri = URI(line)
            // An explicit host:port with no resource path is an inline proxy;
            // a URL with a path/query is treated as a remote list feed.
            val hasProxyPort = uri.port in 1..65535 && (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") && uri.rawQuery == null
            !hasProxyPort
        } catch (_: Exception) { true }
    }

    private fun endpoint(scheme: ProxyScheme, host: String, rawPort: String, username: String? = null, password: String? = null): ProxyEndpoint? {
        val port = rawPort.toIntOrNull() ?: return null
        if (port !in 1..65535 || host.isBlank()) return null
        return ProxyEndpoint(scheme, host.removePrefix("[").removeSuffix("]"), port, username, password)
    }

    private fun decodeComponent(value: String): String =
        URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name())
}
