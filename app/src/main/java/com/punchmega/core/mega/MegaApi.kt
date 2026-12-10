package com.punchmega.core.mega

import com.punchmega.diagnostics.DebugLogger
import com.punchmega.core.proxy.SmartProxyRuntime
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class MegaApi(private val client: OkHttpClient = MegaHttp.metadataClient, private val apiUrl: String = "https://g.api.mega.co.nz/cs", private val phase: (String) -> Unit = {}) {
    private val sequence = AtomicLong(System.currentTimeMillis())
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val cache = ConcurrentHashMap<String, Pair<Long, String>>()

    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun call(commands: List<JsonObject>, folder: String? = null): JsonArray = withContext(Dispatchers.IO) {
        require(commands.isNotEmpty() && commands.size <= 100)
        phase("Connecting to Mega...")
        val endpoint = apiUrl.toHttpUrl().newBuilder().addQueryParameter("id", sequence.incrementAndGet().toString()).apply { if (folder != null) addQueryParameter("n", folder) }.build()
        val request = Request.Builder().url(endpoint).post(JsonArray(commands).toString().toRequestBody("application/json".toMediaType())).build()
        DebugLogger.event("API request count=${commands.size} folder=${folder != null}")
        MegaHttp.execute(request, client).use { response ->
            DebugLogger.event("API HTTP ${response.code}")
            if (response.code == 509 || response.code == 429) throw QuotaExceededException()
            if (!response.isSuccessful) throw MegaApiException("Mega API HTTP ${response.code}", retryable = response.code >= 500)
            phase("Downloading folder index...")
            val body = response.body ?: throw IOException("Empty API response")
            val element = withContext(Dispatchers.Default) { json.decodeFromStream<JsonElement>(body.byteStream()) }
            val result = element as? JsonArray ?: throw MegaApiException("Unexpected Mega API response")
            if (result.size != commands.size) throw MegaApiException("Unexpected Mega API response count")
            result
        }
    }
    companion object {
        fun fileCommand(id: String, folder: Boolean): JsonObject = buildJsonObject {
            put("a", "g"); put("g", 1); put("ssl", 2); put(if (folder) "n" else "p", id)
        }
        fun secureCdnUrl(url: String): String {
            val parsed = url.toHttpUrl()
            require(parsed.scheme == "http" || parsed.scheme == "https") { "Unsupported CDN URL" }
            return if (parsed.scheme == "http") parsed.newBuilder().scheme("https").build().toString() else parsed.toString()
        }
        fun parseObject(result: JsonElement): JsonObject {
            if (result is JsonObject) return result
            val code = (result as? JsonPrimitive)?.intOrNull
            DebugLogger.event("API error code=$code")
            if (code == -17) {
                SmartProxyRuntime.manager.onQuotaLimit()
                throw QuotaExceededException(fromApiError = true)
            }
            val message = when (code) {
                -9 -> "This link or item is unavailable."
                -16 -> "Access to this item is blocked."
                -3, -4 -> "Mega is temporarily unavailable. Please retry."
                -18 -> "This link has exceeded its transfer limit. Please retry later."
                else -> "Mega API error ${code ?: "(invalid response)"}."
            }
            throw MegaApiException(message, retryable = code == -3 || code == -4)
        }
        fun parseResponse(element: JsonElement): JsonObject {
            val array = element as? JsonArray ?: throw MegaApiException("Unexpected Mega API response")
            return parseObject(array.firstOrNull() ?: throw MegaApiException("Empty Mega API response"))
        }
    }
    private suspend fun objects(commands: List<JsonObject>, folder: String?): List<JsonObject> {
        var failure: IOException? = null
        var retriedApiQuotaThroughProxy = false
        for (attempt in 0..3) {
            try { return call(commands, folder).map(::parseObject) }
            catch (e: CancellationException) { throw e }
            catch (e: QuotaExceededException) {
                if (e.fromApiError && !retriedApiQuotaThroughProxy && SmartProxyRuntime.manager.state.value.enabled) {
                    retriedApiQuotaThroughProxy = true
                    SmartProxyRuntime.manager.onQuotaLimit()
                    continue
                }
                throw e
            }
            catch (e: IOException) {
                if ((e is MegaApiException && !e.retryable) || attempt == 3) throw e
                failure = e
                delay(1000L shl attempt)
            }
        }
        throw failure ?: IOException("Mega request failed")
    }
    suspend fun folder(id: String): JsonArray = objects(listOf(buildJsonObject { put("a", "f"); put("c", 1); put("r", 1); put("ca", 1) }), id).first()["f"]?.jsonArray ?: throw MegaApiException("Folder index missing")
    suspend fun file(id: String, folder: String? = null): JsonObject = objects(listOf(fileCommand(id, folder != null)), folder).first()
    fun invalidateCdn(id: String, folder: String? = null) { cache.remove("${folder.orEmpty()}:$id") }
    suspend fun cdn(id: String, folder: String? = null, forceRefresh: Boolean = false): String {
        val cacheKey = "${folder.orEmpty()}:$id"
        if (forceRefresh) cache.remove(cacheKey)
        cache[cacheKey]?.let { if (System.currentTimeMillis() - it.first < 120_000) return it.second }
        val url = secureCdnUrl(file(id, folder)["g"]?.jsonPrimitive?.content ?: throw MegaApiException("Download URL missing"))
        cache[cacheKey] = System.currentTimeMillis() to url
        return url
    }
    suspend fun prefetch(folder: String, ids: List<String>) {
        val unique = ids.distinct().filter { id -> cache["$folder:$id"]?.let { System.currentTimeMillis() - it.first < 120_000 } != true }
        for (chunk in unique.chunked(80)) {
            if (chunk.isEmpty()) continue
            val results = try { objects(chunk.map { fileCommand(it, true) }, folder) }
            catch (e: CancellationException) { throw e }
            catch (e: QuotaExceededException) { throw e }
            catch (_: IOException) { return } // Callers fall back to individual lookups.
            chunk.zip(results).forEach { (id, obj) ->
                obj["g"]?.jsonPrimitive?.content?.let { cache["$folder:$id"] = System.currentTimeMillis() to secureCdnUrl(it) }
            }
        }
    }
}
class MegaApiException(message: String, val retryable: Boolean = false) : IOException(message)
