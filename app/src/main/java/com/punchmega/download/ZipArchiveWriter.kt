package com.punchmega.download

import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One-pass, level-zero ZIP with data descriptors and ZIP64 support. */
class ZipArchiveWriter(output: OutputStream) : Closeable {
    private val zip = ZipOutputStream(output).apply { setMethod(ZipOutputStream.DEFLATED); setLevel(Deflater.NO_COMPRESSION) }
    suspend fun add(path: String, input: InputStream, size: Long, progress: suspend (Long) -> Unit = {}) {
        require(path.isNotBlank() && !path.startsWith('/') && path.split('/').none { it == ".." })
        zip.putNextEntry(ZipEntry(path))
        val buffer = ByteArray(256 * 1024); var count = 0L
        while (count < size) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), size - count).toInt())
            if (n < 0) throw EOFException("Incomplete ZIP entry")
            if (n == 0) continue
            zip.write(buffer, 0, n); count += n; progress(n.toLong())
        }
        if (input.read() != -1) throw java.io.IOException("ZIP entry exceeds expected size")
        zip.closeEntry()
    }
    override fun close() = zip.close()
}
