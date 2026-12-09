package com.punchmega.download

import android.content.Context
import com.punchmega.core.mega.*
import com.punchmega.data.*
import java.io.File
import java.nio.channels.FileChannel
import java.io.RandomAccessFile
import java.io.InputStream
import javax.crypto.CipherInputStream
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Request

/** Bounded small-file pipeline with committed STORED ZIP64 entries and seek-safe resume. */
class ZipDownloadWorker(
    private val context: Context,
    private val dao: QueueDao,
    private val api: MegaApi,
    private val awaitNetwork: suspend () -> Unit = {}
) {
    suspend fun write(entry: DownloadEntry, channel: FileChannel, progress: suspend (Long, Int) -> Unit) = withContext(Dispatchers.IO) {
        val link = MegaUrlParser.parse(entry.link) ?: error("Invalid archive link")
        val folder = if (link.isFolder) link.id else null
        val reportProgress = SerializedProgressReporter(progress)
        val committedRows = dao.zipEntries(entry.id)
        val committed = committedRows.map { ZipCommittedEntry(it.index, it.path, it.crc32, it.size, it.localHeaderOffset, it.nextWriteOffset) }
        var committedBytes = committed.sumOf { it.size }
        val activeBytes = AtomicLong(0L)
        reportProgress.report(committedBytes, committed.size)
        val packedIndexes = committed.mapTo(hashSetOf()) { it.index }
        val all = mutableListOf<ArchiveItem>()
        var after = -1
        while (true) {
            val page = dao.archivePage(entry.id, after)
            if (page.isEmpty()) break
            all += page
            after = page.last().index
        }
        val missing = all.filterNot { it.index in packedIndexes }
        if (folder != null && missing.isNotEmpty()) api.prefetch(folder, missing.take(80).map { it.nodeId })
        ResumableStoredZip64Writer(channel, committed).use { writer ->
            for (batch in missing.chunked(8)) {
                currentCoroutineContext().ensureActive()
                if (folder != null) api.prefetch(folder, batch.map { it.nodeId })
                val small = batch.filter { it.size <= 8L * 1024 * 1024 }
                val staged = coroutineScope {
                    small.map { item -> async(Dispatchers.IO) {
                        downloadSmall(item, folder) { change ->
                            activeBytes.addAndGet(change)
                            reportProgress.report(committedBytes + activeBytes.get().coerceAtLeast(0), packedIndexes.size)
                        }
                    } }.awaitAll().associateBy { it.first }
                }
                try {
                    for (item in batch) {
                        currentCoroutineContext().ensureActive()
                        val committedEntry = if (item.size <= 8L * 1024 * 1024) {
                            val file = staged.getValue(item.index).second
                            file.inputStream().use { input ->
                                writer.append(item.index, item.path, input, item.size) { }
                            }
                        } else {
                            appendLarge(writer, item, folder, activeBytes) { active ->
                                reportProgress.report(committedBytes + activeBytes.get().coerceAtLeast(0), packedIndexes.size)
                            }
                        }
                        channel.force(true)
                        dao.insertZipEntry(ZipEntryEntity(entry.id, committedEntry.index, committedEntry.path, committedEntry.crc32,
                            committedEntry.size, committedEntry.localHeaderOffset, committedEntry.nextWriteOffset))
                        committedBytes += item.size
                        activeBytes.addAndGet(-item.size)
                        packedIndexes.add(item.index)
                        reportProgress.report(committedBytes, packedIndexes.size)
                    }
                } finally {
                    staged.values.forEach { it.second.delete() }
                }
            }
            writer.finish()
        }
    }

    private suspend fun downloadSmall(item: ArchiveItem, folder: String?, onProgress: suspend (Long) -> Unit): Pair<Int, File> {
        val temp = File.createTempFile("punchmega_zip_", ".tmp", context.cacheDir)
        try {
            val key = MegaCrypto.unpack(MegaCrypto.decode(item.nodeKey))
            var url = api.cdn(item.nodeId, folder)
            if (item.size == 0L) return item.index to temp
            var counted = 0L
            TransferRetry.execute(
                operation = {
                    RandomAccessFile(temp, "rw").use { target ->
                        target.setLength(0)
                        MegaStreamDownloader().download(url, target.channel, 0, item.size, key) { offset ->
                            val change = offset - counted
                            counted = offset
                            onProgress(change)
                        }
                    }
                    Unit
                },
                onRetry = {
                    awaitNetwork()
                    url = api.cdn(item.nodeId, folder, forceRefresh = true)
                }
            )
            return item.index to temp
        } catch (error: Throwable) { temp.delete(); throw error }
    }

    private suspend fun appendLarge(
        writer: ResumableStoredZip64Writer,
        item: ArchiveItem,
        folder: String?,
        activeBytes: AtomicLong,
        onProgress: suspend (Long) -> Unit
    ): ZipCommittedEntry {
        var url = api.cdn(item.nodeId, folder)
        var attemptedBytes = 0L
        return TransferRetry.execute(
            operation = {
                val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
                MegaHttp.client.newCall(request).execute().use { response ->
                    if (response.code == 509 || response.code == 429) throw QuotaExceededException()
                    if (response.code == 403 || response.code == 410) throw java.io.IOException("Mega CDN URL expired (${response.code})")
                    if (!response.isSuccessful) throw java.io.IOException("CDN HTTP ${response.code}")
                    val body = response.body ?: throw java.io.IOException("Empty download")
                    val cipher = MegaCrypto.ctr(MegaCrypto.unpack(MegaCrypto.decode(item.nodeKey)), 0)
                    CipherInputStream(body.byteStream(), cipher).use { input ->
                        writer.append(item.index, item.path, input, item.size) { count ->
                            attemptedBytes += count
                            activeBytes.addAndGet(count)
                            onProgress(activeBytes.get())
                        }
                    }
                }
            },
            onRetry = {
                activeBytes.addAndGet(-attemptedBytes)
                attemptedBytes = 0
                onProgress(activeBytes.get().coerceAtLeast(0))
                awaitNetwork()
                url = api.cdn(item.nodeId, folder, forceRefresh = true)
            }
        )
    }
}
