package com.punchmega.core.mega

import com.punchmega.diagnostics.DebugLogger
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
        require(commands.isNotEmpty() && commands.size <= 50)
        val endpoint = apiUrl.toHttpUrl().newBuilder().addQueryParameter("id", sequence.incrementAndGet().toString()).apply { if (folder != null) addQueryParameter("n", folder) }.build()
        val request = Request.Builder().url(endpoint).post(JsonArray(commands).toString().toRequestBody("application/json".toMediaType())).build()
        var failure: IOException? = null
        for (attempt in 0..3) {
            try {
                DebugLogger.event("API request count=${commands.size} folder=${folder != null} attempt=${attempt + 1}")
                return@withContext client.newCall(request).execute().use { response ->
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
            } catch (e: CancellationException) { throw e }
            catch (e: IOException) {
                if (e is QuotaExceededException || (e is MegaApiException && !e.retryable)) throw e
                failure = e
                if (attempt == 3) throw e
                delay(1000L shl attempt)
            }
        }
        throw failure ?: IOException("Mega request failed")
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
        var failure: MegaApiException? = null
        for (attempt in 0..3) {
            try { return call(commands, folder).map(::parseObject) }
            catch (e: MegaApiException) {
                if (!e.retryable || attempt == 3) throw e
                failure = e; delay(1000L shl attempt)
            }
        }
        throw failure ?: MegaApiException("Mega request failed")
    }
    suspend fun folder(id: String): JsonArray = objects(listOf(buildJsonObject { put("a", "f"); put("c", 1); put("r", 1); put("ca", 1) }), id).first()["f"]?.jsonArray ?: throw MegaApiException("Folder index missing")
    suspend fun file(id: String, folder: String? = null): JsonObject = objects(listOf(fileCommand(id, folder != null)), folder).first()
    suspend fun cdn(id: String, folder: String? = null): String {
        val cacheKey = "${folder.orEmpty()}:$id"
        cache[cacheKey]?.let { if (System.currentTimeMillis() - it.first < 120_000) return it.second }
        val url = secureCdnUrl(file(id, folder)["g"]?.jsonPrimitive?.content ?: throw MegaApiException("Download URL missing"))
        cache[cacheKey] = System.currentTimeMillis() to url
        return url
    }
    suspend fun prefetch(folder: String, ids: List<String>) {
        val unique = ids.distinct().filter { id -> cache["$folder:$id"]?.let { System.currentTimeMillis() - it.first < 120_000 } != true }
        for (chunk in unique.chunked(50)) {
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
