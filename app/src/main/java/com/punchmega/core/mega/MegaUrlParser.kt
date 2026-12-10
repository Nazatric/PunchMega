package com.punchmega.core.mega

import androidx.compose.runtime.Immutable
import java.net.URI

@Immutable
data class MegaLink(val id: String, val key: String, val isFolder: Boolean, val targetId: String? = null, val targetIsFolder: Boolean? = null, val original: String)

object MegaUrlParser {
    private val token = Regex("[A-Za-z0-9_-]+")
    private val hostStart = Regex("(?i)(?<![A-Za-z0-9_.-])(?:https?://)?mega\\.(?:nz|co\\.nz)(?=/)")
    private fun whitespace(c: Char) = c.isWhitespace() || Character.isSpaceChar(c) || c == '\u200b' || c == '\ufeff'

    /** Finds modern and legacy public links in pasted chat text, retaining the key-space repair. */
    fun extractAll(input: String): List<MegaLink> {
        val starts = hostStart.findAll(input).map { it.range.first }.toList()
        return starts.mapIndexedNotNull { index, start ->
            val end = starts.getOrNull(index + 1) ?: input.length
            val candidate = input.substring(start, end)
            parseCandidate(candidate) ?: candidate.filterNot(::whitespace).takeIf { it != candidate }?.let(::parseCandidate)
        }.distinctBy { listOf(it.id, it.key, it.isFolder, it.targetId.orEmpty()).joinToString("\\u0000") }
    }

    fun parse(input: String): MegaLink? {
        val first = parseCandidate(input)
        if (first != null) return first
        val stripped = input.filterNot(::whitespace)
        return if (stripped != input) parseCandidate(stripped) else null
    }
    private fun parseCandidate(input: String): MegaLink? {
        val start = hostStart.find(input)?.range?.first ?: return null
        val candidate = input.substring(start)
        // Once a full public key has been read, whitespace before chat prose is a delimiter.
        // Whitespace inside the key is ignored, including zero-width spaces.
        val hash = candidate.indexOf('#')
        if (hash < 0) return null
        val folder = candidate.substring(0, hash).contains("/folder/", ignoreCase = true) || candidate.substring(hash + 1).trimStart().startsWith("F!")
        val expected = if (folder) 22 else 43
        val prefix = candidate.substring(0, hash + 1).filterNot(::whitespace)
        val fragment = candidate.substring(hash + 1)
        val legacyMarker = when { fragment.startsWith("F!") -> "F!"; fragment.startsWith("!") -> "!"; else -> "" }
        var keyStart = 0
        if (legacyMarker.isNotEmpty()) {
            val secondBang = fragment.indexOf('!', legacyMarker.length)
            if (secondBang < 0) return null
            keyStart = secondBang + 1
        }
        val head = fragment.take(keyStart).filterNot(::whitespace)
        val out = StringBuilder(); var count = 0; var index = keyStart
        while (index < fragment.length) {
            val c = fragment[index]
            if (whitespace(c)) {
                if (count >= expected) {
                    val rest = fragment.substring(index).trimStart { whitespace(it) }
                    if (!rest.startsWith('/')) break
                }
                index++; continue
            }
            if (c == '/') break
            if (!(c.isLetterOrDigit() && c.code < 128) && c != '_' && c != '-') break
            out.append(c); count++; index++
        }
        if (out.isEmpty()) return null
        val tail = if (index < fragment.length && fragment[index] == '/') {
            fragment.substring(index).filterNot(::whitespace).trimEnd('.', ',', ')', ']', '>')
        } else ""
        val clean = prefix + head + out + tail
        val url = if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) clean else "https://$clean"
        val uri = try { URI(url) } catch (_: Exception) { return null }
        if (uri.scheme?.lowercase() !in listOf("http", "https") || uri.host?.lowercase() !in listOf("mega.nz", "mega.co.nz")) return null
        val frag = uri.rawFragment ?: return null
        val legacy = Regex("^(F)?!([A-Za-z0-9_-]+)!([A-Za-z0-9_-]+)$").matchEntire(frag)
        if (legacy != null) return MegaLink(legacy.groupValues[2], legacy.groupValues[3], legacy.groupValues[1] == "F", original = clean)
        val path = uri.path.trim('/').split('/')
        if (path.size != 2 || path[0] !in listOf("folder", "file") || !token.matches(path[1])) return null
        val parts = frag.split('/')
        if (parts.size != 1 && parts.size != 3) return null
        if (!token.matches(parts[0]) || (parts.size == 3 && (path[0] != "folder" || parts[1] !in listOf("folder", "file") || !token.matches(parts[2])))) return null
        return MegaLink(path[1], parts[0], path[0] == "folder", parts.getOrNull(2), parts.getOrNull(1)?.let { it == "folder" }, clean)
    }
}
