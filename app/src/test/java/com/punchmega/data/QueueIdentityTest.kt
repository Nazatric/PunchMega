package com.punchmega.data

import org.junit.Assert.*
import org.junit.Test

class QueueIdentityTest {
    private fun item(id: Long, source: String, node: String, mode: String = "file") =
        DownloadEntry(id = id, link = "link", nodeId = node, nodeKey = "key", name = node, relativePath = "Download/PunchMega/", total = 1, sourceId = source, saveMode = mode)

    @Test fun lazyKeysAreSectionPrefixedAndDistinctAcrossSections() {
        val keys = listOf("active", "paused", "completed", "folder", "file").map { QueueIdentity.lazy(it, "3641") }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { it.contains('_') })
    }

    @Test fun pendingQueueDeduplicatesSourceNodeAndModeButNotModeChanges() {
        val entries = listOf(item(1, "folder", "node"), item(2, "folder", "node"), item(3, "folder", "other"), item(4, "folder", "node", "zip"), item(5, "other-folder", "node"))
        val distinct = QueueIdentity.distinctPending(entries)
        assertEquals(listOf(1L, 3L, 4L, 5L), distinct.map { it.id })
    }
}
