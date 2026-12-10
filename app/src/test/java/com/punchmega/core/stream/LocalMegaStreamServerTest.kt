package com.punchmega.core.stream

import com.punchmega.core.mega.MegaCrypto
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMegaStreamServerTest {
    @Test fun headGetAndUnalignedRangeStreamDecryptedBytesAndRejectBadTokens() {
        val rawKey = ByteArray(32) { (it * 7).toByte() }
        val key = MegaCrypto.unpack(rawKey)
        val plain = ByteArray(16_384) { (it * 29 + 3).toByte() }
        val encrypted = MegaCrypto.ctr(key, 0).doFinal(plain)
        val server = LocalMegaStreamServer(plain.size.toLong(), key, "sample video.mp4", { start, end ->
            ByteArrayInputStream(encrypted.copyOfRange(start.toInt(), (end + 1).toInt()))
        })
        try {
            val streamUrl = server.start()
            assertTrue(streamUrl.startsWith("http://127.0.0.1:"))

            val head = open(streamUrl, "HEAD")
            assertEquals(200, head.responseCode)
            assertEquals(plain.size.toString(), head.getHeaderField("Content-Length"))
            assertEquals("bytes", head.getHeaderField("Accept-Ranges"))
            head.disconnect()

            val full = open(streamUrl, "GET")
            assertEquals(200, full.responseCode)
            assertArrayEquals(plain, full.inputStream.use { it.readBytes() })
            full.disconnect()

            val ranged = open(streamUrl, "GET")
            ranged.setRequestProperty("Range", "bytes=17-1042")
            assertEquals(206, ranged.responseCode)
            assertEquals("bytes 17-1042/${plain.size}", ranged.getHeaderField("Content-Range"))
            assertArrayEquals(plain.copyOfRange(17, 1043), ranged.inputStream.use { it.readBytes() })
            ranged.disconnect()

            val invalid = open(streamUrl.replace(Regex("/stream/[0-9a-f]{32}/"), "/stream/${"0".repeat(32)}/"), "GET")
            assertTrue(invalid.responseCode == 403 || invalid.responseCode == 404)
            invalid.disconnect()
        } finally { server.close() }
    }

    private fun open(address: String, method: String): HttpURLConnection =
        (URL(address).openConnection() as HttpURLConnection).apply { requestMethod = method; connectTimeout = 3_000; readTimeout = 3_000 }
}
