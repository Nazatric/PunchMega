package com.punchmega.core.mega
import org.junit.Assert.*
import org.junit.Test
class MegaUrlParserTest {
    @Test fun reportedLink() {
        val raw = "https://mega.nz/folder/401H0aoT#2h1JiBk4ttG 68dF2c6KNtA"
        for (input in listOf(raw, "Check this $raw thanks", raw.replace(" ", "\u200B"), raw.replace("mega.nz", "mega.\u200Bnz"))) {
            val link = MegaUrlParser.parse(input)!!
            assertEquals("401H0aoT", link.id); assertEquals("2h1JiBk4ttG68dF2c6KNtA", link.key)
            assertEquals(16, MegaCrypto.decode(link.key).size)
        }
    }
    @Test fun formats() {
        assertTrue(MegaUrlParser.parse("https://mega.nz/folder/abc#key")!!.isFolder)
        assertFalse(MegaUrlParser.parse("https://mega.nz/file/abc#key")!!.isFolder)
        assertEquals("node", MegaUrlParser.parse("https://mega.nz/folder/abc#key/folder/node")!!.targetId)
        assertEquals(false, MegaUrlParser.parse("https://mega.nz/folder/abc#key/file/node")!!.targetIsFolder)
        assertTrue(MegaUrlParser.parse("mega.nz/#F!abc!key")!!.isFolder)
        assertTrue(MegaUrlParser.parse("mega.nz/#F ! abc ! k e y")!!.isFolder)
        assertFalse(MegaUrlParser.parse("mega.nz/#!abc!key")!!.isFolder)
        assertEquals("key", MegaUrlParser.parse("https://mega.nz/file/abc#k e y")!!.key)
        assertNull(MegaUrlParser.parse("https://evil.example/file/abc#key"))
        assertNull(MegaUrlParser.parse("https://mega.nz/file/abc#key/folder/node"))
        assertTrue(MegaUrlParser.parse("https://mega.co.nz/#F!abc!key")!!.isFolder)
        assertTrue(MegaUrlParser.parse("https://mega.nz/folder/abc#key/folder/node")!!.targetIsFolder!!)
    }
}
