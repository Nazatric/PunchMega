package com.punchmega.download

import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class RetryAndBackoffTest {
    @Test fun socketTimeoutRetriesAndRefreshesCdnWithBackoff() = runBlocking {
        var attempts = 0; var refreshes = 0
        val waits = mutableListOf<Long>()
        val result = TransferRetry.execute(
            operation = { if (attempts++ < 3) throw SocketTimeoutException("timeout") else "ok" },
            onRetry = { refreshes++ }, wait = { waits += it }
        )
        assertEquals("ok", result)
        assertEquals(4, attempts)
        assertEquals(3, refreshes)
        assertEquals(listOf(2_000L, 4_000L, 8_000L), waits)
    }

    @Test fun stopsAfterFiveRetries() = runBlocking {
        var attempts = 0
        try {
            TransferRetry.execute<String>(
                operation = { attempts++; throw SocketTimeoutException("timeout") },
                onRetry = {}, wait = {}
            )
            fail("Expected timeout")
        } catch (_: SocketTimeoutException) { }
        assertEquals(6, attempts)
    }
}
