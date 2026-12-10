package com.punchmega.core.mega

import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request

data class SegmentRange(val index: Int, val start: Long, val end: Long, val offset: Long = start)
class RangeUnsupportedException : IOException("Server or storage does not support ranged downloads")

class SegmentedDownloader(private val client: OkHttpClient = MegaHttp.client) {
    companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val segmentDispatcher = Dispatchers.IO.limitedParallelism(24)
        fun ranges(size: Long, requested: Int): List<SegmentRange> {
            require(size > 0 && requested > 0)
            val blocks = (size + 15) / 16
            val count = minOf(requested.toLong(), blocks).toInt()
            return (0 until count).map { i ->
                val start = (blocks * i / count) * 16
                val end = if (i == count - 1) size else (blocks * (i + 1) / count) * 16
                SegmentRange(i, start, end)
            }
        }
    }
    suspend fun download(url: String, destination: FileChannel, size: Long, key: MegaCrypto.FileKey,
                         segments: List<SegmentRange>, progress: suspend (Int, Long) -> Unit) = coroutineScope {
        require(segments.isNotEmpty() && segments.first().start == 0L && segments.last().end == size)
        require(segments.zipWithNext().all { (a, b) -> a.end == b.start })
        segments.map { segment -> async(segmentDispatcher) {
            require(segment.start % 16 == 0L && segment.offset in segment.start..segment.end)
            if (segment.offset == segment.end) return@async
            val start = segment.offset - segment.offset % 16
            val request = Request.Builder().url(url).header("Range", "bytes=$start-${segment.end - 1}")
                .header("Accept-Encoding", "identity").build()
            MegaHttp.execute(request, client).use { response ->
                if (response.code == 509 || response.code == 429) throw QuotaExceededException()
                if (response.code == 200) throw RangeUnsupportedException()
                if (response.code != 206) throw IOException("Unexpected CDN response: ${response.code}")
                val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(response.header("Content-Range") ?: "")
                    ?: throw IOException("Invalid Content-Range")
                if (match.groupValues[1].toLongOrNull() != start || match.groupValues[2].toLongOrNull() != segment.end - 1 || match.groupValues[3].toLongOrNull() != size) throw IOException("Incorrect Content-Range")
                val input = response.body?.byteStream() ?: throw IOException("Empty CDN response")
                progress(segment.index, start)
                val cipher = MegaCrypto.ctr(key, start)
                val inputBuffer = ByteArray(256 * 1024); val outputBuffer = ByteArray(inputBuffer.size + 16)
                val buffer = ByteBuffer.wrap(outputBuffer); var position = start; var received = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(inputBuffer)
                    if (count < 0) break
                    if (count == 0) continue
                    received += count
                    if (received > segment.end - start) throw IOException("Segment response exceeds requested range")
                    val written = cipher.update(inputBuffer, 0, count, outputBuffer, 0)
                    buffer.clear(); buffer.limit(written)
                    try { while (buffer.hasRemaining()) { val n = destination.write(buffer, position); if (n <= 0) throw IOException("Write made no progress"); position += n } }
                    catch (e: UnsupportedOperationException) { throw RangeUnsupportedException() }
                    catch (e: IOException) { throw RangeUnsupportedException() }
                    progress(segment.index, position)
                }
                val remaining = cipher.doFinal(outputBuffer, 0)
                if (position + remaining > segment.end) throw IOException("Decrypted segment exceeds requested range")
                buffer.clear(); buffer.limit(remaining)
                try { while (buffer.hasRemaining()) { val n = destination.write(buffer, position); if (n <= 0) throw IOException("Write made no progress"); position += n } }
                catch (e: UnsupportedOperationException) { throw RangeUnsupportedException() }
                catch (e: IOException) { throw RangeUnsupportedException() }
                progress(segment.index, position)
                if (position != segment.end) throw EOFException("Incomplete segment")
            }
        } }.awaitAll()
        Unit
    }
}
