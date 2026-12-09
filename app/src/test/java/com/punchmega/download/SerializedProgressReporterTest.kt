package com.punchmega.download

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SerializedProgressReporterTest {
    @Test fun concurrentArchiveProgressCallbacksAreSerialized() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val updates = AtomicInteger()
        val reporter = SerializedProgressReporter { _, _ ->
            val current = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, current) }
            delay(1)
            updates.incrementAndGet()
            active.decrementAndGet()
        }

        (0 until 100).map { index ->
            async(Dispatchers.Default) { reporter.report(index.toLong(), index) }
        }.awaitAll()

        assertEquals(100, updates.get())
        assertEquals(1, peak.get())
    }
}
