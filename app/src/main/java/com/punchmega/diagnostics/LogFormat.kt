package com.punchmega.diagnostics

object LogFormat {
    /** Strip public-link fragment keys, including keys in stack-trace messages. */
    fun redact(text: String): String = text.replace(Regex("(?i)(https?://(?:mega\\.nz|mega\\.co\\.nz)/[^\\s#]*#)[^\\r\\n]*"), "$1[redacted]")
        .replace(Regex("(?i)(mega\\.(?:nz|co\\.nz)/[^\\s#]*#)[^\\r\\n]*"), "$1[redacted]")
}
