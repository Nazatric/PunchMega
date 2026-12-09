package com.punchmega.core.mega

import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MegaStreamDownloaderTest {
    @Test fun resumesAtAlignedOffsetAndTruncatesPartialBlock() = runBlocking {
        val key = MegaCrypto.unpack(ByteArray(32) { it.toByte() })
        val plain = ByteArray(257) { (it * 13).toByte() }
        val encrypted = MegaCrypto.ctr(key, 0).doFinal(plain)
        val file = kotlin.io.path.createTempFile().toFile()
        val server = MockWebServer()
        try {
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 64-256/257").setBody(Buffer().write(encrypted.copyOfRange(64, 257))))
            server.start()
            RandomAccessFile(file, "rw").use { target ->
                target.write(plain.copyOfRange(0, 73))
                MegaStreamDownloader().download(server.url("/file").toString(), target.channel, 73, 257, key) { }
            }
            assertArrayEquals(plain, file.readBytes())
            assertEquals("bytes=64-", server.takeRequest().getHeader("Range"))
        } finally { server.shutdown(); file.delete() }
    }
    @Test fun quotaDoesNotTruncatePartialOutput() = runBlocking {
        val key = MegaCrypto.unpack(ByteArray(32) { it.toByte() })
        val file = kotlin.io.path.createTempFile().toFile()
        val server = MockWebServer()
        try {
            server.enqueue(MockResponse().setResponseCode(509)); server.start()
            RandomAccessFile(file, "rw").use { target ->
                target.write(ByteArray(21) { 42 })
                try { MegaStreamDownloader().download(server.url("/file").toString(), target.channel, 21, 100, key) { }; fail("Expected quota exception") }
                catch (_: QuotaExceededException) { assertEquals(21L, target.length()) }
            }
        } finally { server.shutdown(); file.delete() }
    }
    @Test fun ignoredRangeRestartsFromBeginning() = runBlocking {
        val key = MegaCrypto.unpack(ByteArray(32) { it.toByte() })
        val plain = ByteArray(111) { (it * 5).toByte() }
        val ciphertext = MegaCrypto.ctr(key, 0).doFinal(plain)
        val file = kotlin.io.path.createTempFile().toFile(); val server = MockWebServer()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(ciphertext))); server.start()
            RandomAccessFile(file, "rw").use { target ->
                target.write(ByteArray(35) { 7 })
                MegaStreamDownloader().download(server.url("/file").toString(), target.channel, 35, plain.size.toLong(), key) { }
            }
            assertArrayEquals(plain, file.readBytes())
        } finally { server.shutdown(); file.delete() }
    }
}
