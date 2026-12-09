package com.punchmega.core.mega

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class MegaApi(private val client: OkHttpClient = OkHttpClient()) {
    private val sequence = AtomicLong(System.currentTimeMillis())
    private val json = Json { ignoreUnknownKeys = true }
    private suspend fun call(body: JsonObject, folder: String? = null): JsonObject = withContext(Dispatchers.IO) {
        val endpoint = "https://g.api.mega.co.nz/cs?id=${sequence.incrementAndGet()}" + (folder?.let { "&n=$it" } ?: "")
        val req = Request.Builder().url(endpoint).post(JsonArray(listOf(body)).toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(req).execute().use { response ->
            if (response.code == 509) throw QuotaExceededException()
            check(response.isSuccessful) { "Mega API HTTP ${response.code}" }
            val result = json.parseToJsonElement(response.body?.string() ?: error("Empty API response")).jsonArray.first()
            require(result is JsonObject) { "Mega API error: $result" }
            result
        }
    }
    suspend fun folder(id: String): JsonArray = call(buildJsonObject { put("a", "f"); put("c", 1); put("r", 1); put("ca", 1) }, id)["f"]!!.jsonArray
    suspend fun file(id: String, folder: String? = null): JsonObject = call(buildJsonObject { put("a", "g"); put("g", 1); put(if (folder == null) "p" else "n", id) }, folder)
}
