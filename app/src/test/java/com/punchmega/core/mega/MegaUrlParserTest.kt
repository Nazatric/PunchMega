package com.punchmega.core.mega
import org.junit.Assert.*
import org.junit.Test
class MegaUrlParserTest {
    @Test fun formats() {
        assertTrue(MegaUrlParser.parse("https://mega.nz/folder/abc#key")!!.isFolder)
        assertFalse(MegaUrlParser.parse("https://mega.nz/file/abc#key")!!.isFolder)
        assertEquals("node", MegaUrlParser.parse("https://mega.nz/folder/abc#key/folder/node")!!.targetId)
        assertEquals(false, MegaUrlParser.parse("https://mega.nz/folder/abc#key/file/node")!!.targetIsFolder)
        assertTrue(MegaUrlParser.parse("mega.nz/#F!abc!key")!!.isFolder)
        assertFalse(MegaUrlParser.parse("mega.nz/#!abc!key")!!.isFolder)
        assertEquals("key", MegaUrlParser.parse("https://mega.nz/file/abc#k e y")!!.key)
        assertNull(MegaUrlParser.parse("https://evil.example/file/abc#key"))
        assertNull(MegaUrlParser.parse("https://mega.nz/file/abc#key/folder/node"))
        assertTrue(MegaUrlParser.parse("https://mega.co.nz/#F!abc!key")!!.isFolder)
        assertTrue(MegaUrlParser.parse("https://mega.nz/folder/abc#key/folder/node")!!.targetIsFolder!!)
    }
}
