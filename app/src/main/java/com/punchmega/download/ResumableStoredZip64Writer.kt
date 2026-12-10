package com.punchmega.download

import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A restart-safe ZIP64 writer for STORED entries. A committed boundary is always an entry boundary. */
data class ZipCommittedEntry(
    val index: Int,
    val path: String,
    val crc32: Long,
    val size: Long,
    val localHeaderOffset: Long,
    val nextWriteOffset: Long
)

class ResumableStoredZip64Writer(
    private val channel: FileChannel,
    committed: List<ZipCommittedEntry>
) : Closeable {
    private var offset: Long
    private val entries = committed.sortedBy { it.index }.toMutableList()

    init {
        offset = entries.lastOrNull()?.nextWriteOffset ?: 0L
        require(offset >= 0L && entries.all { it.nextWriteOffset <= offset })
        channel.truncate(offset)
        channel.position(offset)
    }

    suspend fun append(index: Int, path: String, input: InputStream, size: Long, onBytes: suspend (Long) -> Unit = {}): ZipCommittedEntry =
        appendInternal(index, path, input, size, onBytes) { }

    suspend fun appendVerified(
        index: Int, path: String, input: InputStream, size: Long,
        onBytes: suspend (Long) -> Unit = {}, validate: suspend () -> Unit
    ): ZipCommittedEntry = appendInternal(index, path, input, size, onBytes, validate)

    private suspend fun appendInternal(
        index: Int, path: String, input: InputStream, size: Long,
        onBytes: suspend (Long) -> Unit, validate: suspend () -> Unit
    ): ZipCommittedEntry {
        require(index >= 0 && size >= 0 && entries.none { it.index == index })
        val safePath = path.replace('\\', '/')
        require(safePath.isNotBlank() && !safePath.startsWith('/') && safePath.split('/').none { it == ".." })
        val name = safePath.toByteArray(StandardCharsets.UTF_8)
        require(name.size <= 65535)
        val localOffset = offset
        try {
            val header = little(30 + name.size + 20)
                .putInt(LOCAL).putShort(45).putShort((UTF8 or DESCRIPTOR).toShort()).putShort(0).putShort(0).putShort(DOS_DATE)
                .putInt(0).putInt(UINT32_MAX.toInt()).putInt(UINT32_MAX.toInt())
                .putShort(name.size.toShort()).putShort(20).put(name)
                .putShort(ZIP64_EXTRA).putShort(16).putLong(size).putLong(size)
            write(header.ready())

            val crc = CRC32()
            val buffer = ByteArray(128 * 1024)
            var written = 0L
            while (written < size) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), size - written).toInt())
                if (count < 0) throw EOFException("Entry ended at $written of $size bytes")
                if (count == 0) continue
                crc.update(buffer, 0, count)
                write(ByteBuffer.wrap(buffer, 0, count))
                written += count
                onBytes(count.toLong())
            }
            if (input.read() != -1) throw java.io.IOException("Entry contains more than $size bytes")
            validate()
            val checksum = crc.value
            write(little(24).putInt(DATA_DESCRIPTOR).putInt(checksum.toInt()).putLong(size).putLong(size).ready())
            channel.force(false)
            val record = ZipCommittedEntry(index, safePath, checksum, size, localOffset, offset)
            entries.add(record)
            return record
        } catch (failure: Throwable) {
            channel.truncate(localOffset)
            channel.position(localOffset)
            offset = localOffset
            throw failure
        }
    }

    /** Writes the ZIP64 central directory. Call only after every source entry is committed. */
    fun finish(): Long {
        val directoryOffset = offset
        for (entry in entries.sortedBy { it.index }) {
            val name = entry.path.toByteArray(StandardCharsets.UTF_8)
            val record = little(46 + name.size + 28)
                .putInt(CENTRAL).putShort(45).putShort(45).putShort((UTF8 or DESCRIPTOR).toShort()).putShort(0)
                .putShort(0).putShort(DOS_DATE).putInt(entry.crc32.toInt())
                .putInt(UINT32_MAX.toInt()).putInt(UINT32_MAX.toInt())
                .putShort(name.size.toShort()).putShort(28).putShort(0).putShort(0)
                .putShort(0).putInt(0).putInt(UINT32_MAX.toInt()).put(name)
                .putShort(ZIP64_EXTRA).putShort(24).putLong(entry.size).putLong(entry.size).putLong(entry.localHeaderOffset)
            write(record.ready())
        }
        val directorySize = offset - directoryOffset
        val zip64Offset = offset
        write(little(56).putInt(END64).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0)
            .putLong(entries.size.toLong()).putLong(entries.size.toLong()).putLong(directorySize).putLong(directoryOffset).ready())
        write(little(20).putInt(LOCATOR64).putInt(0).putLong(zip64Offset).putInt(1).ready())
        write(little(22).putInt(END).putShort(0).putShort(0).putShort(0xffff.toShort()).putShort(0xffff.toShort())
            .putInt(UINT32_MAX.toInt()).putInt(UINT32_MAX.toInt()).putShort(0).ready())
        channel.force(true)
        return offset
    }

    private fun write(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) {
            val count = channel.write(buffer)
            if (count <= 0) throw java.io.IOException("Could not advance ZIP output channel")
            offset += count
        }
    }

    private fun little(capacity: Int) = ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN)
    private fun ByteBuffer.ready(): ByteBuffer { flip(); return this }
    override fun close() = Unit

    companion object {
        private const val LOCAL = 0x04034b50
        private const val CENTRAL = 0x02014b50
        private const val DATA_DESCRIPTOR = 0x08074b50
        private const val END64 = 0x06064b50
        private const val LOCATOR64 = 0x07064b50
        private const val END = 0x06054b50
        private const val ZIP64_EXTRA: Short = 0x0001
        private const val UTF8 = 0x0800
        private const val DESCRIPTOR = 0x0008
        private const val DOS_DATE: Short = 0x0021
        private const val UINT32_MAX = 0xffffffffL
    }
}
