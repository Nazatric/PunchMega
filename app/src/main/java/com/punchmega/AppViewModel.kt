package com.punchmega

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.punchmega.core.mega.*
import com.punchmega.data.*
import com.punchmega.download.DownloadService
import com.punchmega.download.ZipArchiveName
import com.punchmega.diagnostics.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = QueueDatabase.get(app).queue()
    val settings = SettingsRepository(app)
    val prefs = settings.data.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Settings())
    private val page = MutableStateFlow(0)
    private val filter = MutableStateFlow("All")
    val pageIndex = page.asStateFlow(); val downloadFilter = filter.asStateFlow()
    private val _downloadsRequested = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val downloadsRequested = _downloadsRequested.asSharedFlow()
    val summary = dao.summary().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), QueueSummary(0, 0, 0, 0, 0, 0.0, 0, 0))
    @OptIn(ExperimentalCoroutinesApi::class)
    val downloads = combine(page, filter) { p, f -> p to f }.flatMapLatest { (p, f) -> dao.observePage(f, 100, p * 100) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun setFilter(value: String) { filter.value = value; page.value = 0 }
    fun setPage(value: Int) { page.value = value.coerceAtLeast(0) }
    fun clearDone() { viewModelScope.launch(Dispatchers.IO + handler) { dao.clearDone(); page.value = 0 } }
    val recent = dao.recent().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _tree = MutableStateFlow<MegaTree?>(null); val tree = _tree.asStateFlow()
    private val _browserFolder = MutableStateFlow<String?>(null); val browserFolder = _browserFolder.asStateFlow()
    fun setBrowserFolder(id: String?) { _browserFolder.value = id }
    private val _loading = MutableStateFlow(false); val loading = _loading.asStateFlow()
    private val _phase = MutableStateFlow(""); val phase = _phase.asStateFlow()
    private val _error = MutableStateFlow<String?>(null); val error = _error.asStateFlow()
    private val handler = CoroutineExceptionHandler { _, error -> _error.value = error.message ?: "Unexpected error" }
    fun load(text: String) {
        DebugLogger.event("Link input length=${text.length}")
        val link = MegaUrlParser.parse(text) ?: run { DebugLogger.event("Link parsing failed"); _error.value = "Enter a valid public Mega link"; return }
        viewModelScope.launch(handler) {
            _loading.value = true; _error.value = null; _phase.value = "Connecting to Mega..."
            try {
                withContext(Dispatchers.IO) { DebugLogger.event("Link parsed type=${if (link.isFolder) "folder" else "file"} id=${link.id} keyBytes=${runCatching { MegaCrypto.decode(link.key).size }.getOrDefault(-1)}") }
                _tree.value = MegaTreeResolver(MegaApi(phase = { _phase.value = it }), phase = { _phase.value = it }).resolve(link)
                if (_tree.value?.node(_browserFolder.value) == null) _browserFolder.value = _tree.value?.rootId
                withContext(Dispatchers.IO) { dao.remember(RecentLink(link.original, System.currentTimeMillis())) } }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) { DebugLogger.event("Browse failed: ${e.javaClass.simpleName}: ${e.message}"); _tree.value = null; _browserFolder.value = null; _error.value = e.message ?: "Could not open link" }
            finally { _loading.value = false }
        }
    }
    fun enqueue(ids: Set<String>) {
        val tree = _tree.value ?: return
        viewModelScope.launch(Dispatchers.IO + handler) {
            val files = ids.flatMap { tree.filesBelow(it) }.distinctBy { it.id }
            val unreadable = files.count { it.rawKey == null }
            if (unreadable > 0) _error.value = "$unreadable file(s) could not be decrypted and will not be downloaded."
            if (files.none { it.rawKey != null }) { if (unreadable == 0) _error.value = "No files to download."; return@launch }
            val root = tree.nodes.firstOrNull { it.parent == null || tree.nodes.none { n -> n.id == it.parent } }
            val queue = mutableListOf<DownloadEntry>()
            for (file in files) {
                val key = file.rawKey ?: continue
                val parts = mutableListOf<String>()
                var parent = tree.node(file.parent)
                val seen = mutableSetOf<String>()
                while (parent != null && parent.id != root?.id && seen.add(parent.id)) {
                    parts.add(parent.name); val parentId = parent.parent; parent = tree.node(parentId)
                }
                val directory = SavePathSanitizer.directory(if (tree.link.isFolder) root?.name else null, tree.link.original, parts.reversed())
                queue.add(DownloadEntry(link = tree.link.original, nodeId = file.id, nodeKey = key, name = file.name, relativePath = directory, total = file.size, sourceId = tree.link.id))
            }
            var count = 0
            queue.chunked(100).forEach { count += dao.insertUnique(it) }
            if (count > 0) startService(null, -1) else _error.value = "These files are already in the queue."
        }
    }
    fun enqueueZip(ids: Set<String>) {
        val tree = _tree.value ?: return
        viewModelScope.launch(Dispatchers.IO + handler) {
            val files = ids.flatMap { tree.filesBelow(it) }.distinctBy { it.id }
            val readable = files.filter { it.rawKey != null }
            if (readable.size != files.size) _error.value = "Some files could not be decrypted and will not be included."
            if (readable.isEmpty()) { _error.value = "No readable files to archive."; return@launch }
            val root = tree.node(tree.rootId)
            val names = mutableSetOf<String>()
            val items = readable.mapIndexed { index, file ->
                val parts = mutableListOf<String>(); var parent = tree.node(file.parent); val seen = mutableSetOf<String>()
                while (parent != null && parent.id != root?.id && seen.add(parent.id)) {
                    parts.add(SavePathSanitizer.component(parent.name)); parent = tree.node(parent.parent)
                }
                val directory = parts.asReversed().joinToString("/").let { if (it.isEmpty()) "" else "$it/" }
                val base = SavePathSanitizer.component(file.name)
                var path = directory + base; var suffix = 2
                while (!names.add(path)) { path = directory + SavePathSanitizer.component("${base.take(60)}_${suffix++}") }
                ArchiveItem(0, index, file.id, file.rawKey!!, path, file.size)
            }
            val selectedFolderName = ids.singleOrNull()?.let { tree.node(it)?.takeIf(MegaNode::folder)?.name }
            val name = ZipArchiveName.forSelection(selectedFolderName, if (tree.link.isFolder) root?.name else null, tree.link.original)
                .let { value -> buildString { value.codePoints().limit(80).forEach { appendCodePoint(it) } } }
            val selectionDigest = java.security.MessageDigest.getInstance("SHA-256").apply {
                readable.map { it.id }.sorted().forEach { update(it.toByteArray(Charsets.UTF_8)); update(0) }
            }.digest().joinToString("") { "%02x".format(it) }
            val queue = DownloadEntry(link = tree.link.original, nodeId = selectionDigest, nodeKey = "", name = name, relativePath = "Download/PunchMega/", total = readable.sumOf { it.size }, sourceId = tree.link.id, saveMode = "zip", totalFiles = readable.size)
            if (dao.insertArchive(queue, items) != 0L) startService(null, -1) else _error.value = "This archive is already in the queue."
        }
    }
    fun enqueueLinks(links: List<MegaLink>, asZip: Boolean? = null) {
        val uniqueLinks = links.distinctBy { it.id + ":" + it.key }
        if (uniqueLinks.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO + handler) {
            val defaultZip = settings.data.first().zipDefault
            var inserted = 0
            for (link in uniqueLinks) {
                val tree = MegaTreeResolver(MegaApi()).resolve(link)
                val files = tree.filesBelow(tree.rootId).distinctBy { it.id }.filter { it.rawKey != null }
                if (files.isEmpty()) continue
                val root = tree.node(tree.rootId)
                val shouldZip = asZip ?: (defaultZip && link.isFolder)
                if (shouldZip) {
                    val names = mutableSetOf<String>()
                    val items = files.mapIndexed { index, file ->
                        val parts = mutableListOf<String>()
                        var parent = tree.node(file.parent)
                        val seen = mutableSetOf<String>()
                        while (parent != null && parent.id != root?.id && seen.add(parent.id)) {
                            parts.add(SavePathSanitizer.component(parent.name))
                            parent = tree.node(parent.parent)
                        }
                        val directory = parts.asReversed().joinToString("/").let { if (it.isEmpty()) "" else "$it/" }
                        val base = SavePathSanitizer.component(file.name)
                        var path = directory + base; var suffix = 2
                        while (!names.add(path)) path = directory + SavePathSanitizer.component("${base.take(60)}_${suffix++}")
                        ArchiveItem(0, index, file.id, file.rawKey!!, path, file.size)
                    }
                    val name = ZipArchiveName.forSelection(null, root?.name, link.original)
                    val digest = java.security.MessageDigest.getInstance("SHA-256").apply {
                        files.map { it.id }.sorted().forEach { update(it.toByteArray(Charsets.UTF_8)); update(0) }
                    }.digest().joinToString("") { "%02x".format(it) }
                    val zip = DownloadEntry(link = link.original, nodeId = digest, nodeKey = "", name = name,
                        relativePath = "Download/PunchMega/", total = files.sumOf { it.size }, sourceId = link.id,
                        saveMode = "zip", totalFiles = files.size)
                    if (dao.insertArchive(zip, items) != 0L) inserted++
                } else {
                    val entries = files.map { file ->
                        val parts = mutableListOf<String>()
                        var parent = tree.node(file.parent)
                        val seen = mutableSetOf<String>()
                        while (parent != null && parent.id != root?.id && seen.add(parent.id)) {
                            parts.add(parent.name)
                            parent = tree.node(parent.parent)
                        }
                        val path = SavePathSanitizer.directory(if (link.isFolder) root?.name else null, link.original, parts.reversed())
                        DownloadEntry(link = link.original, nodeId = file.id, nodeKey = file.rawKey!!,
                            name = file.name, relativePath = path, total = file.size, sourceId = link.id)
                    }
                    inserted += entries.chunked(100).sumOf { dao.insertUnique(it) }
                }
            }
            if (inserted > 0) {
                startService(null, -1)
                _downloadsRequested.tryEmit(Unit)
            } else _error.value = "No new readable files were added to the queue."
        }
    }

    fun action(action: String, id: Long) {
        try { startService(action, id) } catch (e: Exception) { _error.value = e.message ?: "Could not start download service" }
    }
    private fun startService(action: String?, id: Long) {
        val app = getApplication<Application>()
        ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java).setAction(action).putExtra("id", id))
    }
}
