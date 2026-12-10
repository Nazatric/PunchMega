package com.punchmega.core.mega

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

class QuotaExceededException(val fromApiError: Boolean = false) : java.io.IOException("MEGA transfer quota reached. Switch network/IP, refresh proxies, or resume later.")

/** Streams to a seekable pending file. The caller owns persistence, publication and deletion. */
class MegaStreamDownloader(private val client: OkHttpClient = MegaHttp.client) {
    suspend fun download(url: String, destination: FileChannel, downloadedBytes: Long, totalBytes: Long, key: MegaCrypto.FileKey, onProgress: suspend (Long) -> Unit) = withContext(Dispatchers.IO) {
        require(downloadedBytes in 0..totalBytes)
        require(destination.size() >= downloadedBytes) { "Persisted offset exceeds file length" }
        val requestedOffset = downloadedBytes - downloadedBytes % 16
        val request = Request.Builder().url(url).header("Range", "bytes=$requestedOffset-").header("Accept-Encoding", "identity").build()
        MegaHttp.execute(request, client).use { response ->
            if (response.code == 509 || response.code == 429) throw QuotaExceededException()
            if (response.code != 206 && response.code != 200) throw java.io.IOException("Unexpected CDN response: ${response.code}")
            // A server that ignores Range returned the full body: discard the old prefix.
            val offset = if (response.code == 200) 0L else requestedOffset
            if (response.code == 206) {
                val range = response.header("Content-Range") ?: throw java.io.IOException("Missing Content-Range")
                val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(range) ?: throw java.io.IOException("Invalid Content-Range")
                if (match.groupValues[1].toLong() != offset || match.groupValues[3].toLong() != totalBytes) throw java.io.IOException("Incorrect Content-Range")
            }
            val input = response.body?.byteStream() ?: throw java.io.IOException("Empty CDN response")
            onProgress(offset); destination.truncate(offset); destination.position(offset)
            val cipher = MegaCrypto.ctr(key, offset); val buffer = ByteArray(256 * 1024); var position = offset
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                if (position + count > totalBytes) throw java.io.IOException("CDN response exceeds expected size")
                val plain = cipher.update(buffer, 0, count)
                if (plain != null) { val out = ByteBuffer.wrap(plain); while (out.hasRemaining()) destination.write(out); position += plain.size; onProgress(position) }
            }
            val tail = cipher.doFinal()
            if (tail.isNotEmpty()) { val out = ByteBuffer.wrap(tail); while (out.hasRemaining()) destination.write(out); position += tail.size; onProgress(position) }
            if (position != totalBytes) throw java.io.EOFException("Incomplete download: $position / $totalBytes")
        }
    }
}
