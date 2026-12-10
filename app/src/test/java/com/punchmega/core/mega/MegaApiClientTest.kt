package com.punchmega.core.mega

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class MegaApiClientTest {
    @Test fun singleAndBatchUseSslAndMapHandles() = runBlocking {
        val server = MockWebServer()
        try {
            server.enqueue(MockResponse().setBody("[{\"g\":\"http://cdn.example/a\"}]"))
            server.enqueue(MockResponse().setBody("[{\"g\":\"http://cdn.example/b\"},{\"g\":\"https://cdn.example/c\"}]"))
            server.start()
            val api = MegaApi(apiUrl = server.url("/cs").toString())
            assertEquals("https://cdn.example/a", api.cdn("a", "root"))
            val single = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonArray.single().jsonObject
            assertEquals(2, single.getValue("ssl").jsonPrimitive.int)
            assertEquals("a", single.getValue("n").jsonPrimitive.content)
            api.prefetch("root", listOf("b", "c"))
            val batch = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonArray
            assertEquals(listOf("b", "c"), batch.map { it.jsonObject.getValue("n").jsonPrimitive.content })
            assertTrue(batch.all { it.jsonObject.getValue("ssl").jsonPrimitive.int == 2 })
            assertEquals("https://cdn.example/b", api.cdn("b", "root"))
            assertEquals("https://cdn.example/c", api.cdn("c", "root"))
            assertEquals(2, server.requestCount)
            assertEquals(2, MegaApi.fileCommand("public", false).getValue("ssl").jsonPrimitive.int)
            assertEquals("public", MegaApi.fileCommand("public", false).getValue("p").jsonPrimitive.content)
        } finally { server.shutdown() }
    }
    @Test fun eoverquotaMapsToQuotaRecovery() {
        try {
            MegaApi.parseObject(JsonPrimitive(-17))
            fail("-17 must be treated as a quota pause")
        } catch (_: QuotaExceededException) { }
    }

    @Test fun expiredCdnRefreshBypassesBriefUrlCache() = runBlocking {
        val server = MockWebServer()
        try {
            server.enqueue(MockResponse().setBody("[{\"g\":\"https://cdn.example/old\"}]"))
            server.enqueue(MockResponse().setBody("[{\"g\":\"https://cdn.example/new\"}]"))
            server.start()
            val api = MegaApi(apiUrl = server.url("/cs").toString())
            assertEquals("https://cdn.example/old", api.cdn("node", "folder"))
            assertEquals("https://cdn.example/old", api.cdn("node", "folder"))
            assertEquals(1, server.requestCount)
            assertEquals("https://cdn.example/new", api.cdn("node", "folder", forceRefresh = true))
            assertEquals(2, server.requestCount)
        } finally { server.shutdown() }
    }

}
