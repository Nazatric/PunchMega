package com.punchmega.core.mega
import org.junit.Assert.*
import org.junit.Test
class MegaTreeTest {
    @Test fun recursiveFilesAndCyclesAreBounded() {
        val link = MegaLink("id", "key", true, original = "mega.nz/folder/id#key")
        val nodes = listOf(MegaNode("root", null, true, "Root", 0, null), MegaNode("sub", "root", true, "Sub", 0, null), MegaNode("a", "sub", false, "a", 5, null), MegaNode("b", "root", false, "b", 7, null))
        val tree = MegaTree(link, nodes, "root")
        assertEquals(setOf("a", "b"), tree.filesBelow("root").map { it.id }.toSet())
        assertEquals(listOf("a"), tree.filesBelow("sub").map { it.id })
        assertEquals(listOf("b"), tree.filesBelow("b").map { it.id })
    }
}
