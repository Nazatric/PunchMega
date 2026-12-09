package com.punchmega.download
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
class ZipArchiveWriterTest {
    @Test fun nestedEntriesRoundTrip() = runBlocking {
        val files = linkedMapOf("first.txt" to "first".toByteArray(), "nested/second.bin" to ByteArray(1000) { it.toByte() })
        val output = ByteArrayOutputStream()
        ZipArchiveWriter(output).use { writer -> files.forEach { (name, bytes) -> writer.add(name, ByteArrayInputStream(bytes), bytes.size.toLong()) } }
        val result = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { input ->
            while (true) { val entry = input.nextEntry ?: break; assertEquals(java.util.zip.ZipEntry.DEFLATED, entry.method); result[entry.name] = input.readBytes(); input.closeEntry() }
        }
        assertEquals(files.keys, result.keys)
        files.forEach { (name, bytes) -> assertArrayEquals(bytes, result[name]) }
    }
}
