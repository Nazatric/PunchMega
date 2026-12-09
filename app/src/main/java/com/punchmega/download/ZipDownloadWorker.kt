package com.punchmega.download

import android.content.Context
import com.punchmega.core.mega.*
import com.punchmega.data.*
import java.io.File
import java.io.RandomAccessFile
import java.io.OutputStream
import java.util.Collections
import javax.crypto.CipherInputStream
import kotlinx.coroutines.*
import okhttp3.Request

/** Stages at most four small files (32 MiB total); larger files stream directly into the ZIP. */
class ZipDownloadWorker(private val context: Context, private val dao: QueueDao, private val api: MegaApi) {
    suspend fun write(entry: DownloadEntry, output: OutputStream, progress: suspend (Long, Int) -> Unit) = withContext(Dispatchers.IO) {
        val link = MegaUrlParser.parse(entry.link) ?: error("Invalid archive link")
        val folder = if (link.isFolder) link.id else null
        var bytes = 0L; var packed = 0; var after = -1
        ZipArchiveWriter(output).use { zip ->
            while (true) {
                val page = dao.archivePage(entry.id, after)
                if (page.isEmpty()) break
                if (folder != null) api.prefetch(folder, page.map { it.nodeId })
                var i = 0
                while (i < page.size) {
                    currentCoroutineContext().ensureActive()
                    val first = page[i]
                    if (first.size <= 8L * 1024 * 1024) {
                        val group = page.drop(i).takeWhile { it.size <= 8L * 1024 * 1024 }.take(4)
                        val temporary = Collections.synchronizedList(mutableListOf<File>())
                        try {
                            val files = coroutineScope { group.map { item -> async(Dispatchers.IO) {
                                val temp = File.createTempFile("punchmega_zip_", ".tmp", context.cacheDir); temporary.add(temp)
                                if (item.size > 0) {
                                    val url = api.cdn(item.nodeId, folder)
                                    RandomAccessFile(temp, "rw").use { target ->
                                        MegaStreamDownloader().download(url, target.channel, 0, item.size, MegaCrypto.unpack(MegaCrypto.decode(item.nodeKey))) { }
                                    }
                                }
                                temp
                            } }.awaitAll() }
                            group.zip(files).forEach { (item, file) ->
                                file.inputStream().use { input -> zip.add(item.path, input, item.size) { n -> bytes += n; progress(bytes, packed) } }
                                file.delete(); packed++; progress(bytes, packed)
                            }
                        } finally { temporary.forEach { it.delete() } }
                        i += group.size
                    } else {
                        val url = api.cdn(first.nodeId, folder)
                        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
                        MegaHttp.client.newCall(request).execute().use { response ->
                            if (response.code == 509 || response.code == 429) throw QuotaExceededException()
                            if (!response.isSuccessful) throw java.io.IOException("CDN HTTP ${response.code}")
                            val body = response.body ?: throw java.io.IOException("Empty download")
                            val cipher = MegaCrypto.ctr(MegaCrypto.unpack(MegaCrypto.decode(first.nodeKey)), 0)
                            CipherInputStream(body.byteStream(), cipher).use { input -> zip.add(first.path, input, first.size) { n -> bytes += n; progress(bytes, packed) } }
                        }
                        packed++; progress(bytes, packed); i++
                    }
                }
                after = page.last().index
            }
        }
    }
}
