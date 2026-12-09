package com.punchmega.core.mega

import androidx.compose.runtime.Immutable
import com.punchmega.diagnostics.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** A decrypted public node. Key material never appears in UI labels or logs. */
@Immutable
data class MegaNode(val id: String, val parent: String?, val folder: Boolean, val name: String, val size: Long, val rawKey: String?)
@Immutable
data class MegaTree(val link: MegaLink, val nodes: List<MegaNode>, val rootId: String) {
    private val byParent = nodes.groupBy { it.parent }
    private val byId = nodes.associateBy { it.id }
    private val aggregate: Map<String, Triple<Int, Long, Int>> = run {
        val remaining = nodes.associate { it.id to byParent[it.id].orEmpty().size }.toMutableMap()
        val totals = nodes.associate { it.id to if (it.folder) Triple(0, 0L, 0) else Triple(1, it.size, 0) }.toMutableMap()
        val ready = java.util.ArrayDeque<String>()
        remaining.filterValues { it == 0 }.keys.forEach { ready.add(it) }
        while (ready.isNotEmpty()) {
            val id = ready.removeFirst(); val parent = byId[id]?.parent ?: continue
            if (parent !in remaining) continue
            val child = totals.getValue(id); val old = totals.getValue(parent)
            totals[parent] = Triple(old.first + child.first, old.second + child.second, old.third + child.third + if (byId[id]?.folder == true) 1 else 0)
            val left = remaining.getValue(parent) - 1; remaining[parent] = left
            if (left == 0) ready.add(parent)
        }
        totals
    }
    fun children(id: String) = byParent[id].orEmpty()
    fun node(id: String?) = id?.let(byId::get)
    fun fileCount(id: String) = aggregate[id]?.first ?: 0
    fun recursiveSize(id: String) = aggregate[id]?.second ?: 0L
    fun folderCount(id: String) = aggregate[id]?.third ?: 0
    fun filesBelow(id: String): List<MegaNode> {
        val result = mutableListOf<MegaNode>()
        val visited = mutableSetOf<String>()
        val pending = java.util.ArrayDeque<String>()
        pending.add(id)
        while (pending.isNotEmpty()) {
            val nodeId = pending.removeLast()
            if (!visited.add(nodeId)) continue
            val node = byId[nodeId] ?: continue
            if (!node.folder) result.add(node)
            else byParent[nodeId].orEmpty().asReversed().forEach { pending.add(it.id) }
        }
        return result
    }
}
class MegaTreeResolver(private val api: MegaApi = MegaApi(), private val phase: (String) -> Unit = {}) {
    suspend fun resolve(link: MegaLink): MegaTree = withContext(Dispatchers.IO) {
        if (!link.isFolder) {
            val raw = MegaCrypto.decode(link.key)
            val key = MegaCrypto.unpack(raw)
            val metadata = api.file(link.id)
            val name = MegaCrypto.attributeName(metadata.getValue("at").jsonPrimitive.content, key.aesKey)
            val size = metadata.getValue("s").jsonPrimitive.long
            MegaTree(link, listOf(MegaNode(link.id, null, false, name, size, link.key)), link.id)
        } else {
            val items = api.folder(link.id)
            phase("Decrypting ${items.size} items...")
            withContext(Dispatchers.Default) { decodeFolder(link, items) { DebugLogger.event(it) } }
        }
    }
    companion object {
        fun decodeFolder(link: MegaLink, response: JsonArray, log: (String) -> Unit = {}): MegaTree {
            val shared = MegaCrypto.decode(link.key)
            require(shared.size == 16) { "Invalid folder key" }
            val decodedNodes = response.mapNotNull { item ->
                runCatching {
                    val obj = item.jsonObject
                    val type = obj["t"]?.jsonPrimitive?.int ?: error("Missing node type")
                    if (type !in 0..2) return@runCatching null
                    val id = obj.getValue("h").jsonPrimitive.content
                    val folder = type != 0
                    val attr = obj["a"]?.jsonPrimitive?.content
                    val candidates = obj["k"]?.jsonPrimitive?.content?.split('/')?.mapNotNull { it.substringAfter(':', "").takeIf(String::isNotEmpty) }.orEmpty()
                    val decoded = candidates.firstNotNullOfOrNull { encoded ->
                        runCatching {
                            val key = MegaCrypto.decryptNodeKey(MegaCrypto.decode(encoded), shared)
                            require(key.size == if (folder) 16 else 32) { "Wrong node key length" }
                            val name = if (attr == null) "" else MegaCrypto.attributeName(attr, if (folder) key else MegaCrypto.unpack(key).aesKey)
                            key to name
                        }.getOrNull()
                    }
                    if (decoded == null && attr != null) log("Unable to decrypt attributes for node $id")
                    MegaNode(id, obj["p"]?.jsonPrimitive?.content, folder,
                        if (decoded == null && attr != null) "Unreadable item" else decoded?.second.orEmpty(),
                        obj["s"]?.jsonPrimitive?.longOrNull ?: 0,
                        decoded?.first?.let { java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it) })
                }.onFailure { log("Skipping malformed folder node: ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()
            }
            val nodes = decodedNodes.distinctBy { it.id }
            if (nodes.size != decodedNodes.size) log("Ignored duplicate node handles")
            val ids = nodes.map { it.id }.toHashSet()
            val roots = nodes.filter { it.folder && (it.parent.isNullOrEmpty() || it.parent !in ids) }
            val folderIds = response.mapNotNull { item -> runCatching { item.jsonObject.takeIf { it["t"]?.jsonPrimitive?.int == 1 }?.get("h")?.jsonPrimitive?.content }.getOrNull() }.toSet()
            val root = roots.firstOrNull { it.id == link.id } ?: roots.firstOrNull { it.id in folderIds } ?: roots.firstOrNull() ?: error("Folder root missing")
            val target = link.targetId ?: root.id
            require(nodes.any { it.id == target && (link.targetIsFolder == null || it.folder == link.targetIsFolder) }) { "Linked node not found" }
            log("Decoded ${nodes.size} nodes; root ${root.id}")
            return MegaTree(link, nodes, target)
        }
    }
}
