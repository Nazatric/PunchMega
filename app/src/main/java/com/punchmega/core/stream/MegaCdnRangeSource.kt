package com.punchmega.core.stream

import com.punchmega.core.mega.MegaApi
import com.punchmega.core.mega.MegaHttp
import com.punchmega.core.mega.QuotaExceededException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.Response

/** Opens encrypted CDN byte ranges and refreshes signed download URLs after expiry. */
class MegaCdnRangeSource(
    private val api: MegaApi,
    private val nodeId: String,
    private val folderId: String?,
    private val size: Long
) {
    fun open(startInclusive: Long, endInclusive: Long): InputStream = runBlocking(Dispatchers.IO) {
        require(startInclusive >= 0L && endInclusive >= startInclusive && endInclusive < size)
        var url = api.cdn(nodeId, folderId)
        repeat(2) { attempt ->
            val request = Request.Builder().url(url)
                .header("Range", "bytes=$startInclusive-$endInclusive")
                .header("Accept-Encoding", "identity")
                .build()
            val response = MegaHttp.execute(request)
            if (response.code == 403 || response.code == 410) {
                response.close()
                if (attempt == 0) { url = api.cdn(nodeId, folderId, forceRefresh = true); return@repeat }
                throw IOException("MEGA stream URL expired")
            }
            if (response.code == 509 || response.code == 429) {
                response.close()
                throw QuotaExceededException()
            }
            if (response.code != 206) {
                val code = response.code
                response.close()
                throw IOException("Unexpected MEGA range response: HTTP $code")
            }
            val expectedRange = "bytes $startInclusive-$endInclusive/$size"
            if (response.header("Content-Range") != expectedRange) {
                response.close()
                throw IOException("Incorrect MEGA stream Content-Range")
            }
            val body = response.body ?: run { response.close(); throw IOException("Empty MEGA stream response") }
            return@runBlocking ClosingResponseInputStream(body.byteStream(), response)
        }
        throw IOException("Could not refresh MEGA stream URL")
    }

    private class ClosingResponseInputStream(input: InputStream, private val response: Response) : FilterInputStream(input) {
        override fun close() {
            try { super.close() } finally { response.close() }
        }
    }
}
