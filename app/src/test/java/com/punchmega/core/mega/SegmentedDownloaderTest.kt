package com.punchmega.core.mega

import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class SegmentedDownloaderTest {
    @Test fun alignedSegmentsAndPartialResume() = runBlocking {
        val size = 1_000_003
        val plain = ByteArray(size) { (it * 31).toByte() }
        val key = MegaCrypto.unpack(ByteArray(32) { (it * 3).toByte() })
        val encrypted = MegaCrypto.ctr(key, 0).doFinal(plain)
        val ranges = SegmentedDownloader.ranges(size.toLong(), 6)
        assertTrue(ranges.all { it.start % 16 == 0L })
        assertEquals(size.toLong(), ranges.sumOf { it.end - it.start })
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val m = Regex("bytes=(\\d+)-(\\d+)").matchEntire(request.getHeader("Range")!!)!!
                val start = m.groupValues[1].toInt(); val end = m.groupValues[2].toInt()
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $start-$end/$size").setBody(Buffer().write(encrypted.copyOfRange(start, end + 1)))
            }
        }
        server.start(); val file = kotlin.io.path.createTempFile().toFile()
        try {
            RandomAccessFile(file, "rw").use { destination ->
                destination.setLength(size.toLong())
                val partial = ranges[0].start + 73
                destination.seek(ranges[0].start); destination.write(plain.copyOfRange(0, 73))
                val resumed = ranges.map { if (it.index == 0) it.copy(offset = partial) else it }
                SegmentedDownloader().download(server.url("/file").toString(), destination.channel, size.toLong(), key, resumed) { _, _ -> }
            }
            assertArrayEquals(plain, file.readBytes())
        } finally { server.shutdown(); file.delete() }
    }
}
