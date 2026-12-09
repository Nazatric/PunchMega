package com.punchmega.diagnostics
import org.junit.Assert.*
import org.junit.Test
class LogFormatTest {
    @Test fun redactLinkKeys() {
        val result = LogFormat.redact("failed https://mega.nz/folder/id#secret_key/file/node")
        assertFalse(result.contains("secret_key")); assertTrue(result.contains("[redacted]"))
    }
}
