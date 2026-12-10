package com.punchmega.core.mega

import com.punchmega.core.proxy.SmartProxyRuntime
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

object MegaHttp {
    val client: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 32 })
        .connectionPool(ConnectionPool(32, 5, TimeUnit.MINUTES))
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS).retryOnConnectionFailure(true).build()
    val metadataClient: OkHttpClient = client.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS).callTimeout(240, TimeUnit.SECONDS).build()

    /** Direct-first routing with per-request SmartProxy fallback after quota responses. */
    suspend fun execute(request: Request, baseClient: OkHttpClient = client): Response = withContext(Dispatchers.IO) {
        val manager = SmartProxyRuntime.manager
        val routeImmediately = manager.shouldRouteThroughProxy()
        if (!routeImmediately) {
            val direct = baseClient.newCall(request).execute()
            if (direct.code !in QUOTA_HTTP_CODES) return@withContext direct
            direct.close()
            manager.onQuotaLimit()
        }
        if (!manager.state.value.enabled) throw QuotaExceededException()

        val tried = mutableSetOf<String>()
        repeat(2) { round ->
            val proxies = manager.getProxySnapshot()
                .filter { it.bannedUntilEpochMs <= System.currentTimeMillis() }
                .map { it.endpoint }
            for (endpoint in proxies) {
                if (!tried.add(endpoint.normalizedKey)) continue
                try {
                    val response = manager.clientFor(endpoint).newCall(request).execute()
                    if (response.code in PROXY_FAILURE_HTTP_CODES) {
                        manager.recordFailure(endpoint)
                        response.close()
                        continue
                    }
                    manager.recordSuccess(endpoint)
                    return@withContext response
                } catch (_: IOException) {
                    manager.recordFailure(endpoint)
                }
            }
            if (round == 0) runCatching {
                manager.refresh { feedUrl ->
                    val feedRequest = Request.Builder().url(feedUrl).get().build()
                    baseClient.newCall(feedRequest).execute().use { response ->
                        if (!response.isSuccessful) throw IOException("Proxy feed HTTP ${response.code}")
                        response.body?.string().orEmpty()
                    }
                }
            }
        }
        throw QuotaExceededException()
    }

    private val QUOTA_HTTP_CODES = setOf(429, 509)
    private val PROXY_FAILURE_HTTP_CODES = setOf(403, 407, 429, 509)
}
