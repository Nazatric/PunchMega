package com.punchmega.core.mega

import androidx.compose.runtime.Immutable
import java.net.URI

@Immutable
data class MegaLink(val id: String, val key: String, val isFolder: Boolean, val targetId: String? = null, val targetIsFolder: Boolean? = null, val original: String)

object MegaUrlParser {
    private val token = Regex("[A-Za-z0-9_-]+")
    fun parse(input: String): MegaLink? {
        val clean = input.filterNot { it.isWhitespace() }
        val url = if (clean.startsWith("http://") || clean.startsWith("https://")) clean else "https://$clean"
        val uri = try { URI(url) } catch (_: Exception) { return null }
        if (uri.scheme !in listOf("http", "https") || uri.host?.lowercase() !in listOf("mega.nz", "mega.co.nz")) return null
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
