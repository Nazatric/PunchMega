package com.punchmega.core.mega

import com.punchmega.diagnostics.DebugLogger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class MegaApi(private val client: OkHttpClient = MegaHttp.client) {
    private val sequence = AtomicLong(System.currentTimeMillis())
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private suspend fun call(body: JsonObject, folder: String? = null): JsonObject = withContext(Dispatchers.IO) {
        val endpoint = "https://g.api.mega.co.nz/cs?id=${sequence.incrementAndGet()}" + (folder?.let { "&n=$it" } ?: "")
        val req = Request.Builder().url(endpoint).post(JsonArray(listOf(body)).toString().toRequestBody("application/json".toMediaType())).build()
        DebugLogger.event("API request action=${body["a"]?.jsonPrimitive?.content} folder=${folder != null}")
        client.newCall(req).execute().use { response ->
            DebugLogger.event("API HTTP ${response.code}")
            if (response.code == 509 || response.code == 429) throw QuotaExceededException()
            check(response.isSuccessful) { "Mega API HTTP ${response.code}" }
            parseResponse(json.parseToJsonElement(response.body?.string() ?: error("Empty API response")))
        }
    }
    companion object {
        fun parseResponse(element: JsonElement): JsonObject {
            val array = element as? JsonArray ?: throw MegaApiException("Unexpected Mega API response")
            val result = array.firstOrNull() ?: throw MegaApiException("Empty Mega API response")
            if (result is JsonObject) { DebugLogger.event("API response object fields=${result.keys.joinToString(",")}"); return result }
            val code = (result as? JsonPrimitive)?.intOrNull
            DebugLogger.event("API error code=$code")
            val message = when (code) {
                -9 -> "This link or item is unavailable."
                -16 -> "Access to this item is blocked."
                -3 -> "Mega is temporarily unavailable. Please retry."
                -18 -> "This link has exceeded its transfer limit. Please retry later."
                else -> "Mega API error ${code ?: "(invalid response)"}."
            }
            throw MegaApiException(message)
        }
    }
    suspend fun folder(id: String): JsonArray = call(buildJsonObject { put("a", "f"); put("c", 1); put("r", 1); put("ca", 1) }, id)["f"]!!.jsonArray
    suspend fun file(id: String, folder: String? = null): JsonObject = call(buildJsonObject { put("a", "g"); put("g", 1); put(if (folder == null) "p" else "n", id) }, folder)
}

class MegaApiException(message: String) : java.io.IOException(message)
