package com.punchmega.core.proxy

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartProxyTest {
    @Test fun parsesProxyFormsCredentialsFeedsCommentsAndDuplicates() {
        val config = """# ignored comment
            192.0.2.1:8080
            http://192.0.2.1:8080
            https://secure.example:8443
            socks4://192.0.2.4:1080
            socks5://user:pass@192.0.2.5:1080
            http://user:base64/a+b==@192.0.2.6:8080
            192.0.2.7:3128@user:YWJj/2RlZg==
            #PROXY_LIST_URL https://example.test/proxies.txt
            http://example.test/other-list.txt
        """.trimIndent()

        val parsed = SmartProxyParser.parse(config)

        assertEquals(6, parsed.proxies.size)
        assertEquals(listOf("https://example.test/proxies.txt", "http://example.test/other-list.txt"), parsed.feedUrls)
        assertEquals(1, parsed.feedLines.size)
        assertEquals("base64/a+b==", parsed.proxies.first { it.host == "192.0.2.6" }.password)
        assertEquals("YWJj/2RlZg==", parsed.proxies.first { it.host == "192.0.2.7" }.password)
        assertEquals(ProxyScheme.SOCKS4, parsed.proxies.first { it.host == "192.0.2.4" }.scheme)
        assertEquals(ProxyScheme.SOCKS5, parsed.proxies.first { it.host == "192.0.2.5" }.scheme)
    }

    @Test fun banCooldownIsClampedAndProxySnapshotIncludesBannedEntries() {
        var now = 1_000L
        val endpoint = SmartProxyParser.parseProxy("198.51.100.1:8080")!!
        val manager = SmartProxyManager(initialConfiguration = endpoint.toString(), clock = { now }, banCooldownMs = { 1_000L })
        manager.setConfiguration("198.51.100.1:8080")

        manager.recordFailure(endpoint)
        assertEquals(now + 10_000L, manager.getProxySnapshot().single().bannedUntilEpochMs)
        assertNull(manager.nextProxy())
        assertEquals(endpoint, manager.getProxySnapshot().single().endpoint)

        now += 10_001L
        assertEquals(endpoint, manager.nextProxy())
        manager.recordSuccess(endpoint)
        assertEquals(0L, manager.getProxySnapshot().single().bannedUntilEpochMs)
    }

    @Test fun partialFeedFailureKeepsSuccessfulFeedProxies() = runBlocking {
        val manager = SmartProxyManager(initialConfiguration = """#PROXY_LIST_URL https://good.test/list
#PROXY_LIST_URL https://bad.test/list
192.0.2.1:8080""")
        val result = manager.refresh { url ->
            if (url.contains("good")) "192.0.2.2:8080\nsocks5://192.0.2.3:1080" else error("offline")
        }

        assertEquals(1, result.successfulSources)
        assertEquals(2, result.totalSources)
        assertEquals(3, result.proxyCount)
        assertEquals(1, manager.state.value.successfulSources)
        assertEquals(2, manager.state.value.totalSources)
    }

    @Test fun pruneDropsOnlyDeadInlineEntriesAndPreservesFeedLinesVerbatim() {
        val feed = "  #PROXY_LIST_URL https://example.test/feed  "
        val manager = SmartProxyManager(initialConfiguration = "$feed\n192.0.2.1:8080\n# keep me\n192.0.2.2:8080")
        val live = SmartProxyParser.parseProxy("192.0.2.2:8080")!!

        val result = manager.pruneDeadInline(setOf(live.normalizedKey))

        assertTrue(result.lines().contains(feed))
        assertTrue(result.lines().contains("# keep me"))
        assertFalse(result.contains("192.0.2.1"))
        assertTrue(result.contains("192.0.2.2"))
    }

    @Test fun enablingSmartProxyWakesStalledWorkersImmediatelyAndModeUpdatesAreVisible() = runBlocking {
        val manager = SmartProxyManager()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { manager.wakeChannel.first() }
        manager.configure(enabled = true, mode = ProxyRoutingMode.ALWAYS)

        waiting.await()
        assertTrue(manager.state.value.enabled)
        assertEquals(ProxyRoutingMode.ALWAYS, manager.state.value.routingMode)
        assertTrue(manager.shouldRouteThroughProxy())
    }

    @Test fun testAllProxiesIncludesBannedEntriesAndReportsCounts() = runBlocking {
        val manager = SmartProxyManager(initialConfiguration = "192.0.2.1:80\n192.0.2.2:80")
        manager.recordFailure(manager.getProxySnapshot().first().endpoint)
        val result = manager.testAllProxies(concurrency = 20, timeoutMs = 4_000) { endpoint, _ -> endpoint.host.endsWith("2") }

        assertEquals(2, result.total)
        assertEquals(2, result.tested)
        assertEquals(1, result.working)
        assertEquals(1, result.failed)
        assertNotNull(manager.getProxySnapshot().firstOrNull { it.endpoint.host.endsWith("2") && it.working == true })
    }
}
