package com.punchmega.core.proxy

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

enum class ProxyRoutingMode { ON_QUOTA, ALWAYS }

data class ProxyHealth(
    val endpoint: ProxyEndpoint,
    val bannedUntilEpochMs: Long = 0L,
    val failures: Int = 0,
    val working: Boolean? = null
)

data class SmartProxySnapshot(
    val enabled: Boolean = false,
    val routingMode: ProxyRoutingMode = ProxyRoutingMode.ON_QUOTA,
    val proxies: List<ProxyHealth> = emptyList(),
    val successfulSources: Int = 0,
    val totalSources: Int = 0,
    val quotaWindowUntilEpochMs: Long = 0L,
    val lastRefreshEpochMs: Long = 0L
) {
    val status: String get() = when {
        !enabled -> "Off"
        proxies.isEmpty() -> "No proxies"
        quotaWindowUntilEpochMs > System.currentTimeMillis() -> "Active on 509"
        else -> "Ready · ${proxies.size} proxies"
    }
}

data class ProxyTestProgress(val tested: Int = 0, val working: Int = 0, val failed: Int = 0, val total: Int = 0)
data class ProxyRefreshResult(val successfulSources: Int, val totalSources: Int, val proxyCount: Int)

/**
 * Thread-safe runtime SmartProxy pool. Configuration and routing mode are published as one
 * immutable StateFlow snapshot; [wakeChannel] notifies stalled transfers after user changes.
 */
class SmartProxyManager(
    private val baseClient: OkHttpClient = OkHttpClient(),
    initialConfiguration: String = "",
    private val clock: () -> Long = System::currentTimeMillis,
    private val banCooldownMs: () -> Long = { 60_000L },
    private val refreshIntervalMs: () -> Long = { 30 * 60_000L }
) {
    private data class MutableHealth(var bannedUntil: Long = 0L, var failures: Int = 0, var working: Boolean? = null)

    private val lock = Any()
    private val refreshMutex = Mutex()
    @Volatile private var configuration = initialConfiguration
    private val health = ConcurrentHashMap<String, Pair<ProxyEndpoint, MutableHealth>>()
    private val _state = MutableStateFlow(SmartProxySnapshot())
    val state: StateFlow<SmartProxySnapshot> = _state.asStateFlow()
    private val _testProgress = MutableStateFlow(ProxyTestProgress())
    val testProgress: StateFlow<ProxyTestProgress> = _testProgress.asStateFlow()
    val wakeChannel = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val proxiedClients = object : LinkedHashMap<String, OkHttpClient>(MAX_CLIENTS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OkHttpClient>?): Boolean = size > MAX_CLIENTS
    }

    init { installParsed(SmartProxyParser.parse(configuration).proxies) }

    fun setConfiguration(value: String) {
        configuration = value
        val parsed = SmartProxyParser.parse(value)
        installParsed(parsed.proxies)
        publish()
        wakeStalledWorkers()
    }

    fun configurationText(): String = configuration

    fun configure(enabled: Boolean, mode: ProxyRoutingMode = state.value.routingMode) {
        synchronized(lock) { _state.value = _state.value.copy(enabled = enabled, routingMode = mode) }
        wakeStalledWorkers()
    }

    fun setRoutingMode(mode: ProxyRoutingMode) = configure(state.value.enabled, mode)

    fun wakeStalledWorkers() { wakeChannel.tryEmit(Unit) }

    fun onQuotaLimit(windowMs: Long = DEFAULT_QUOTA_WINDOW_MS) {
        synchronized(lock) {
            _state.value = _state.value.copy(quotaWindowUntilEpochMs = clock() + windowMs.coerceAtLeast(0L))
        }
    }

    fun shouldRouteThroughProxy(): Boolean {
        val snapshot = state.value
        return snapshot.enabled && (snapshot.routingMode == ProxyRoutingMode.ALWAYS || snapshot.quotaWindowUntilEpochMs > clock())
    }

    /** Includes banned entries so the proxy tester can probe/recover them. */
    fun getProxySnapshot(): List<ProxyHealth> = health.values.map { (endpoint, value) ->
        synchronized(value) { ProxyHealth(endpoint, value.bannedUntil, value.failures, value.working) }
    }.sortedBy { it.endpoint.normalizedKey }

    fun nextProxy(excludedKeys: Set<String> = emptySet()): ProxyEndpoint? {
        val now = clock()
        return getProxySnapshot().firstOrNull { it.bannedUntilEpochMs <= now && it.endpoint.normalizedKey !in excludedKeys }?.endpoint
    }

    fun recordSuccess(endpoint: ProxyEndpoint) {
        health[endpoint.normalizedKey]?.second?.let { entry -> synchronized(entry) { entry.bannedUntil = 0L; entry.working = true } }
        publish()
    }

    fun recordFailure(endpoint: ProxyEndpoint) {
        health[endpoint.normalizedKey]?.second?.let { entry ->
            synchronized(entry) {
                entry.failures++
                entry.working = false
                val cooldown = banCooldownMs().coerceAtLeast(MIN_BAN_COOLDOWN_MS)
                entry.bannedUntil = clock() + cooldown
            }
        }
        publish()
    }

    /** Feed sources are fetched concurrently. One failed source does not discard successful ones. */
    suspend fun refresh(force: Boolean = false, fetchFeed: suspend (String) -> String): ProxyRefreshResult = refreshMutex.withLock {
        val now = clock()
        val current = state.value
        if (!force && current.lastRefreshEpochMs > 0L && now - current.lastRefreshEpochMs < refreshIntervalMs().coerceAtLeast(0L)) {
            return@withLock ProxyRefreshResult(current.successfulSources, current.totalSources, current.proxies.size)
        }
        val parsed = SmartProxyParser.parse(configuration)
        val results = coroutineScope {
            parsed.feedUrls.map { url -> async(Dispatchers.IO) {
                val body: String? = try { fetchFeed(url) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                url to body
            } }.awaitAll()
        }
        val fetched = results.mapNotNull { it.second }.flatMap { body -> SmartProxyParser.parse(body).proxies }
        val inline = parsed.proxies
        installParsed((inline + fetched).distinctBy { it.normalizedKey })
        synchronized(lock) {
            _state.value = _state.value.copy(
                successfulSources = results.count { it.second != null },
                totalSources = parsed.feedUrls.size,
                lastRefreshEpochMs = clock()
            )
        }
        publish()
        wakeStalledWorkers()
        ProxyRefreshResult(results.count { it.second != null }, parsed.feedUrls.size, health.size)
    }

    /** Tests every configured proxy, including banned entries, with bounded parallelism. */
    suspend fun testAllProxies(
        concurrency: Int = 20,
        timeoutMs: Long = 4_000L,
        probe: suspend (ProxyEndpoint, Long) -> Boolean
    ): ProxyTestProgress = coroutineScope {
        val snapshot = getProxySnapshot()
        val semaphore = Semaphore(concurrency.coerceAtLeast(1))
        var tested = 0
        var working = 0
        var failed = 0
        _testProgress.value = ProxyTestProgress(total = snapshot.size)
        snapshot.map { item -> async(Dispatchers.IO) {
            semaphore.withPermit {
                val ok = try { withTimeout(timeoutMs.coerceAtLeast(1L)) { probe(item.endpoint, timeoutMs) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
                if (ok) recordSuccess(item.endpoint) else recordFailure(item.endpoint)
                synchronized(_testProgress) {
                    tested++
                    if (ok) working++ else failed++
                    _testProgress.value = ProxyTestProgress(tested, working, failed, snapshot.size)
                }
            }
        } }.awaitAll()
        _testProgress.value
    }

    /** Removes failed inline entries but preserves all feed lines and comments byte-for-byte. */
    fun pruneDeadInline(workingKeys: Set<String>): String {
        val lines = configuration.split('\n')
        val kept = lines.filter { raw ->
            val trim = raw.trim()
            when {
                trim.startsWith("#PROXY_LIST_URL", ignoreCase = true) -> true
                trim.isEmpty() || trim.startsWith('#') -> true
                else -> {
                    val endpoint = SmartProxyParser.parseProxy(trim)
                    endpoint == null || endpoint.normalizedKey in workingKeys
                }
            }
        }
        val updated = kept.joinToString("\n")
        setConfiguration(updated)
        return updated
    }

    /** LRU clients reuse OkHttp's base dispatcher and connection pool. */
    fun clientFor(endpoint: ProxyEndpoint, proxyTimeoutMs: Long = 4_000L): OkHttpClient = synchronized(proxiedClients) {
        val cacheKey = "${endpoint.normalizedKey}|$proxyTimeoutMs"
        proxiedClients[cacheKey] ?: run {
            val javaProxy = Proxy(
                if (endpoint.scheme == ProxyScheme.SOCKS4 || endpoint.scheme == ProxyScheme.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved(endpoint.host, endpoint.port)
            )
            val auth = if (endpoint.username != null) Authenticator { _: Route?, response: Response ->
                if (response.request.header("Proxy-Authorization") != null) return@Authenticator null
                response.request.newBuilder().header("Proxy-Authorization", Credentials.basic(endpoint.username, endpoint.password.orEmpty())).build()
            } else Authenticator.NONE
            baseClient.newBuilder()
                .proxy(javaProxy)
                .proxyAuthenticator(auth)
                .connectTimeout(proxyTimeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
                .readTimeout(proxyTimeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
                .build()
                .also { proxiedClients[cacheKey] = it }
        }
    }

    fun clearClientCache() = synchronized(proxiedClients) { proxiedClients.clear() }

    private fun installParsed(endpoints: List<ProxyEndpoint>) {
        val old = health.toMap()
        health.clear()
        endpoints.distinctBy { it.normalizedKey }.forEach { endpoint ->
            val value = old[endpoint.normalizedKey]?.second ?: MutableHealth()
            health[endpoint.normalizedKey] = endpoint to value
        }
        publish()
    }

    private fun publish() {
        synchronized(lock) { _state.value = _state.value.copy(proxies = getProxySnapshot()) }
    }

    companion object {
        private const val MAX_CLIENTS = 32
        private const val MIN_BAN_COOLDOWN_MS = 10_000L
        const val DEFAULT_QUOTA_WINDOW_MS = 15 * 60_000L
    }
}
