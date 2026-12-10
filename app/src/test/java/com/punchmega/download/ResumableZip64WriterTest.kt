package com.punchmega.download

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ResumableZip64WriterTest {
    @Test fun interruptedTailIsDiscardedAndCommittedEntriesRemainReadable() = runBlocking {
        val file = File.createTempFile("punchmega-resume", ".zip")
        try {
            val sources = linkedMapOf(
                "one.txt" to "first entry".toByteArray(),
                "nested/two.bin" to ByteArray(4097) { (it * 3).toByte() },
                "nested/three.txt" to "third".toByteArray(),
                "four.txt" to ByteArray(11_000) { (it * 7).toByte() },
                "five.txt" to "last entry".toByteArray()
            )
            val records = mutableListOf<ZipCommittedEntry>()
            RandomAccessFile(file, "rw").use { raf ->
                ResumableStoredZip64Writer(raf.channel, emptyList()).use { writer ->
                    sources.entries.take(3).forEachIndexed { index, (path, bytes) ->
                        records += writer.append(index, path, ByteArrayInputStream(bytes), bytes.size.toLong())
                    }
                }
                raf.channel.position(raf.channel.size())
                raf.write("interrupted garbage".toByteArray())
            }
            RandomAccessFile(file, "rw").use { raf ->
                ResumableStoredZip64Writer(raf.channel, records).use { writer ->
                    sources.entries.drop(3).forEachIndexed { offset, (path, bytes) ->
                        records += writer.append(offset + 3, path, ByteArrayInputStream(bytes), bytes.size.toLong())
                    }
                    writer.finish()
                }
            }
            ZipFile(file).use { zip ->
                assertEquals(sources.size, zip.entries().asSequence().count())
                sources.forEach { (path, expected) ->
                    val entry: java.util.zip.ZipEntry = zip.getEntry(path) ?: throw AssertionError("Missing $path")
                    assertEquals(java.util.zip.ZipEntry.STORED, entry.method)
                    assertArrayEquals(expected, zip.getInputStream(entry).use { it.readBytes() })
                }
            }
        } finally { file.delete() }
    }

    @Test fun validationFailureRollsBackUnverifiedZipEntry() = runBlocking {
        val file = File.createTempFile("punchmega-verify", ".zip")
        try {
            RandomAccessFile(file, "rw").use { raf ->
                val writer = ResumableStoredZip64Writer(raf.channel, emptyList())
                try {
                    writer.appendVerified(0, "bad", ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3, validate = { error("MAC mismatch") })
                    fail("Expected validation failure")
                } catch (error: IllegalStateException) { assertEquals("MAC mismatch", error.message) }
                assertEquals(0L, raf.channel.size())
                val valid = writer.append(1, "good", ByteArrayInputStream(byteArrayOf(9)), 1)
                assertEquals(1, valid.index)
            }
        } finally { file.delete() }
    }

    @Test fun failedEntryRollsBackToLastCommittedBoundary() = runBlocking {
        val file = File.createTempFile("punchmega-partial", ".zip")
        try {
            lateinit var first: ZipCommittedEntry
            RandomAccessFile(file, "rw").use { raf ->
                val writer = ResumableStoredZip64Writer(raf.channel, emptyList())
                first = writer.append(0, "kept", ByteArrayInputStream(byteArrayOf(1)), 1)
                try { writer.append(1, "partial", ByteArrayInputStream(byteArrayOf(1)), 8); fail("Expected EOF") }
                catch (_: java.io.EOFException) { }
                assertEquals(first.nextWriteOffset, raf.channel.size())
            }
        } finally { file.delete() }
    }
}
