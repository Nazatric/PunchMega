package com.punchmega.core.mega

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiLinkParserTest {
    @Test fun extractsMixedLinksFromChatAndRepairsSplitKeysWithoutDuplicates() {
        val folder = "https://mega.nz/folder/401H0aoT#2h1JiBk4ttG 68dF2c6KNtA"
        val legacy = "https://mega.nz/#F!folderId!folderKey"
        val file = "https://mega.co.nz/file/fileId#${"a".repeat(43)}"
        val text = "Here are the files:\n$folder\nThen $legacy, and $file\nAgain: $legacy"

        val links = MegaUrlParser.extractAll(text)

        assertEquals(3, links.size)
        assertEquals("401H0aoT", links[0].id)
        assertEquals("2h1JiBk4ttG68dF2c6KNtA", links[0].key)
        assertTrue(links[0].isFolder)
        assertEquals("folderId", links[1].id)
        assertEquals("folderKey", links[1].key)
        assertTrue(links[1].isFolder)
        assertEquals("fileId", links[2].id)
        assertEquals("a".repeat(43), links[2].key)
        assertEquals(links, MegaUrlParser.extractAll(text))
    }
}
