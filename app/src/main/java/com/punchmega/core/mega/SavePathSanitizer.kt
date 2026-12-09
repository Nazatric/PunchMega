package com.punchmega.core.mega

object SavePathSanitizer {
    fun component(value: String): String {
        val cleaned = value.replace(Regex("[/\\\\:*?\"<>|#!\\p{Cntrl}]"), "_")
            .replace(Regex("_+"), "_").trim().trim('.')
        // Limit both characters and UTF-8 bytes without splitting surrogate pairs.
        val result = StringBuilder()
        var index = 0; var count = 0; var bytes = 0
        while (index < cleaned.length && count < 80) {
            val cp = cleaned.codePointAt(index)
            val chars = String(Character.toChars(cp))
            val size = chars.toByteArray(Charsets.UTF_8).size
            if (bytes + size > 240) break
            result.append(chars); bytes += size; count++; index += Character.charCount(cp)
        }
        return result.toString().trimEnd('.').ifBlank { "_" }
    }
    fun rootName(rootName: String?, pastedLink: String): String =
        if (!rootName.isNullOrBlank()) component(rootName) else component(pastedLink.trim().replace(Regex("^https?://", RegexOption.IGNORE_CASE), ""))
    fun directory(rootName: String?, pastedLink: String, nested: List<String> = emptyList()): String =
        (listOf("Download", "PunchMega", rootName(rootName, pastedLink)) + nested.map(::component)).joinToString("/") + "/"
}
