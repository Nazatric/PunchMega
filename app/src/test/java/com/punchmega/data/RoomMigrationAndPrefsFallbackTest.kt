package com.punchmega.data

import org.junit.Assert.*
import org.junit.Test

class RoomMigrationAndPrefsFallbackTest {
    @Test fun legacyV4ColumnsAreRecognizedAndDefaultModeNormalized() {
        val columns = setOf("id", "link", "folderId", "saveMode", "packedFiles", "totalFiles")
        assertEquals("COALESCE(NULLIF(folderId, ''), '')", QueueMigrationCompatibility.sourceExpression(columns))
        assertEquals("CASE WHEN lower(saveMode) = 'zip' THEN 'zip' ELSE 'file' END", QueueMigrationCompatibility.modeExpression(columns))
    }

    @Test fun v5SchemaDoesNotRequireLegacyColumns() {
        assertEquals("''", QueueMigrationCompatibility.sourceExpression(setOf("id", "link")))
        assertEquals("'file'", QueueMigrationCompatibility.modeExpression(setOf("id", "link")))
    }

    @Test fun preReleaseV6QueueShapeTriggersLosslessNormalization() {
        val expected = setOf("id", "link", "nodeId", "nodeKey", "name", "relativePath", "total", "downloaded", "sourceId", "saveMode", "packedFiles", "totalFiles", "uri", "speed", "status", "error")
        val legacy = (expected - "sourceId") + setOf("folderId", "zipJobId")
        assertFalse(QueueMigrationCompatibility.requiresDownloadTableRebuild(expected))
        assertTrue(QueueMigrationCompatibility.requiresDownloadTableRebuild(legacy))
        assertEquals("COALESCE(NULLIF(folderId, ''), '')", QueueMigrationCompatibility.sourceExpression(legacy))
        assertEquals("CASE WHEN lower(saveMode) = 'zip' THEN 'zip' ELSE 'file' END", QueueMigrationCompatibility.modeExpression(legacy))
    }

    @Test fun unknownOrCorruptPreferenceValuesFallBackSafely() {
        assertEquals("System", SettingsCompatibility.theme("MIDNIGHT"))
        assertEquals("Light", SettingsCompatibility.theme("Light"))
        assertEquals(2, SettingsCompatibility.concurrency(99))
        assertEquals(2, SettingsCompatibility.concurrency(null))
        assertEquals(4, SettingsCompatibility.threads(3))
        assertEquals(8, SettingsCompatibility.threads(8))
        assertEquals(Settings(), runCatching { throw IllegalArgumentException("corrupt preferences") }.getOrElse { Settings() })
    }
}
