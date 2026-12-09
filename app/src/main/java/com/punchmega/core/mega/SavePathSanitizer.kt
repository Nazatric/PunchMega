package com.punchmega.core.mega

object SavePathSanitizer {
    fun component(value: String): String = value.replace(Regex("[/\\\\:*?\"<>|#!\\p{Cntrl}]"), "_")
        .replace(Regex("_+"), "_").trim().trim('.').take(80).ifBlank { "_" }
    fun rootName(rootName: String?, pastedLink: String): String =
        if (!rootName.isNullOrBlank()) component(rootName) else component(pastedLink.trim().replace(Regex("^https?://", RegexOption.IGNORE_CASE), ""))
    fun directory(rootName: String?, pastedLink: String, nested: List<String> = emptyList()): String =
        (listOf("Download", "PunchMega", rootName(rootName, pastedLink)) + nested.map(::component)).joinToString("/") + "/"
}
