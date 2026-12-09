package com.punchmega.core.mega
import org.junit.Assert.*
import org.junit.Test
class SavePathSanitizerTest {
    @Test fun paths() {
        assertEquals("Download/PunchMega/MyArchive/Sub/", SavePathSanitizer.directory("MyArchive", "https://mega.nz/x", listOf("Sub")))
        assertEquals("Download/PunchMega/mega.nz_file_abc_key/", SavePathSanitizer.directory(null, "https://mega.nz/file/abc#key"))
        assertEquals("a_b_c", SavePathSanitizer.component("a///b:*c"))
        assertEquals(80, SavePathSanitizer.component("a".repeat(100)).length)
        assertTrue(SavePathSanitizer.component("界".repeat(100)).toByteArray(Charsets.UTF_8).size <= 240)
        assertEquals("_", SavePathSanitizer.component(".."))
    }
}
