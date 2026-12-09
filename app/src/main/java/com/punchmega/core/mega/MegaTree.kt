package com.punchmega.core.mega

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** A decrypted public node. Key material never appears in UI labels or logs. */
@Immutable
data class MegaNode(val id: String, val parent: String?, val folder: Boolean, val name: String, val size: Long, val rawKey: String?)
@Immutable
data class MegaTree(val link: MegaLink, val nodes: List<MegaNode>, val rootId: String) {
    fun children(id: String) = nodes.filter { it.parent == id }
    fun filesBelow(id: String): List<MegaNode> {
        val byParent = nodes.groupBy { it.parent }
        val result = mutableListOf<MegaNode>()
        val visited = mutableSetOf<String>()
        fun visit(nodeId: String) {
            if (!visited.add(nodeId)) return
            val node = nodes.firstOrNull { it.id == nodeId } ?: return
            if (!node.folder) result.add(node) else byParent[nodeId].orEmpty().forEach { visit(it.id) }
        }
        visit(id)
        return result
    }
}
class MegaTreeResolver(private val api: MegaApi = MegaApi()) {
    suspend fun resolve(link: MegaLink): MegaTree = withContext(Dispatchers.IO) {
        if (!link.isFolder) {
            val raw = MegaCrypto.decode(link.key)
            val key = MegaCrypto.unpack(raw)
            val metadata = api.file(link.id)
            val name = MegaCrypto.attributeName(metadata.getValue("at").jsonPrimitive.content, key.aesKey)
            val size = metadata.getValue("s").jsonPrimitive.long
            MegaTree(link, listOf(MegaNode(link.id, null, false, name, size, link.key)), link.id)
        } else {
            val shared = MegaCrypto.decode(link.key)
            require(shared.size == 16) { "Invalid folder key" }
            val nodes = api.folder(link.id).mapNotNull { item ->
                val obj = item.jsonObject
                val type = obj["t"]?.jsonPrimitive?.int ?: return@mapNotNull null
                if (type !in 0..2) return@mapNotNull null
                val id = obj.getValue("h").jsonPrimitive.content
                val folder = type != 0
                val attr = obj["a"]?.jsonPrimitive?.content
                val candidates = obj["k"]?.jsonPrimitive?.content?.split('/')?.mapNotNull { it.substringAfter(':', "").takeIf(String::isNotEmpty) }.orEmpty()
                val decoded = candidates.firstNotNullOfOrNull { encoded ->
                    runCatching {
                        val key = MegaCrypto.decryptNodeKey(MegaCrypto.decode(encoded), shared)
                        val name = if (attr == null) "" else MegaCrypto.attributeName(attr, if (folder) key else MegaCrypto.unpack(key).aesKey)
                        key to name
                    }.getOrNull()
                }
                // The root node may omit attributes; children must not silently acquire bogus names.
                if (decoded == null && attr != null) error("Unable to decrypt node attributes")
                MegaNode(id, obj["p"]?.jsonPrimitive?.content, folder, decoded?.second.orEmpty(), obj["s"]?.jsonPrimitive?.longOrNull ?: 0, decoded?.first?.let { java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it) })
            }
            val root = nodes.firstOrNull { n -> n.parent == null || nodes.none { it.id == n.parent } } ?: error("Folder root missing")
            val target = link.targetId ?: root.id
            require(nodes.any { it.id == target && (link.targetIsFolder == null || it.folder == link.targetIsFolder) }) { "Linked node not found" }
            MegaTree(link, nodes, target)
        }
    }
}
