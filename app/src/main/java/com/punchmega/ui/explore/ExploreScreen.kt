package com.punchmega.ui.explore

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.punchmega.AppViewModel
import com.punchmega.ui.components.*
import com.punchmega.core.mega.*
import com.punchmega.core.proxy.SmartProxyRuntime
import com.punchmega.core.stream.*
import com.punchmega.data.QueueIdentity
import com.punchmega.download.DownloadText
import com.punchmega.download.LocalStreamingService
import com.punchmega.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable fun ExploreScreen(vm: AppViewModel, incoming: String) {
    val tree by vm.tree.collectAsStateWithLifecycle(); val loading by vm.loading.collectAsStateWithLifecycle(); val phase by vm.phase.collectAsStateWithLifecycle(); val error by vm.error.collectAsStateWithLifecycle(); val recent by vm.recent.collectAsStateWithLifecycle()
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val clipboard = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    val browserFolder by vm.browserFolder.collectAsStateWithLifecycle()
    val preferences by vm.prefs.collectAsStateWithLifecycle()
    var pendingSelection by remember { mutableStateOf<Set<String>?>(null) }
    var pendingZip by remember { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingSelection?.let { ids -> if (pendingZip) vm.enqueueZip(ids) else vm.enqueue(ids) }; pendingSelection = null
    }
    fun enqueue(ids: Set<String>, zip: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingSelection = ids; pendingZip = zip; notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (zip) vm.enqueueZip(ids) else vm.enqueue(ids)
    }
    fun streamFile(item: MegaNode, sourceTree: MegaTree) {
        val encodedKey = item.rawKey ?: run { Toast.makeText(context, "This file cannot be decrypted", Toast.LENGTH_SHORT).show(); return }
        scope.launch {
            var server: LocalMegaStreamServer? = null
            try {
                val folder = if (sourceTree.link.isFolder) sourceTree.link.id else null
                val key = MegaCrypto.unpack(MegaCrypto.decode(encodedKey))
                val rangeSource = MegaCdnRangeSource(MegaApi(), item.id, folder, item.size)
                lateinit var created: LocalMegaStreamServer
                created = LocalMegaStreamServer(
                    item.size, key, item.name,
                    openEncryptedRange = { start, end -> rangeSource.open(start, end) },
                    onConnectionCountChanged = { count -> LocalMegaStreamRuntime.notifyConnections(context, item.name, count) },
                    onStopped = {
                        LocalMegaStreamRuntime.finished(created)
                        runCatching { context.startService(Intent(context, LocalStreamingService::class.java).setAction(LocalStreamingService.ACTION_STOP)) }
                    }
                )
                server = created
                val address = withContext(Dispatchers.IO) { created.start() }
                LocalMegaStreamRuntime.install(created)
                LocalMegaStreamRuntime.startForeground(context, item.name)
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(address), LocalMegaStreamServer.mimeType(item.name))
                context.startActivity(Intent.createChooser(view, "Stream with"))
            } catch (_: android.content.ActivityNotFoundException) {
                server?.close(); LocalMegaStreamRuntime.stop()
                Toast.makeText(context, "No compatible media player is installed", Toast.LENGTH_LONG).show()
            } catch (failure: Exception) {
                server?.close(); LocalMegaStreamRuntime.stop()
                Toast.makeText(context, "Could not start stream: ${failure.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
            }
        }
    }
    var clipboardLink by remember { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, clipboard) {
        fun detect() {
            val value = runCatching { clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() }.getOrNull()
            clipboardLink = value?.takeIf { MegaUrlParser.extractAll(it).isNotEmpty() }
        }
        val listener = ClipboardManager.OnPrimaryClipChangedListener { detect() }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) detect() }
        clipboard.addPrimaryClipChangedListener(listener); lifecycle.addObserver(observer); if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) detect()
        onDispose { clipboard.removePrimaryClipChangedListener(listener); lifecycle.removeObserver(observer) }
    }
    var text by remember { mutableStateOf(incoming) }
    var detectedLinks by remember { mutableStateOf<List<MegaLink>>(emptyList()) }
    var multiConfirmOpen by remember { mutableStateOf(false) }
    fun processLinkText(value: String) {
        val links = MegaUrlParser.extractAll(value)
        when {
            links.isEmpty() -> vm.load(value)
            preferences.autoQueueLinks -> vm.enqueueLinks(links)
            links.size == 1 -> vm.load(links.first().original)
            else -> { detectedLinks = links; multiConfirmOpen = true }
        }
    }
    LaunchedEffect(incoming) {
        if (incoming.isNotBlank()) {
            text = incoming
            val links = MegaUrlParser.extractAll(incoming)
            val autoQueueIncoming = vm.settings.data.first().autoQueueLinks
            if (links.isNotEmpty()) {
                if (autoQueueIncoming) vm.enqueueLinks(links)
                else if (links.size == 1) vm.load(links.first().original)
                else { detectedLinks = links; multiConfirmOpen = true }
            }
        }
    }
    val current = browserFolder ?: tree?.rootId
    var selected by remember(tree) { mutableStateOf(emptySet<String>()) }
    var query by remember { mutableStateOf("") }; var searchOpen by remember { mutableStateOf(false) }; var linkSheetOpen by remember { mutableStateOf(false) }; var sort by remember { mutableStateOf("Name") }; var menu by remember { mutableStateOf(false) }
    val node = tree?.node(current)
    BackHandler(enabled = tree != null && current != tree?.rootId) { vm.setBrowserFolder(node?.parent ?: tree?.rootId) }
    if (multiConfirmOpen) AlertDialog(
        onDismissRequest = { multiConfirmOpen = false },
        title = { Text("${detectedLinks.size} MEGA links found") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Choose how to add these shared links.")
                detectedLinks.take(6).forEach { link -> Text(link.original, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
                if (detectedLinks.size > 6) Text("and ${detectedLinks.size - 6} more", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = { multiConfirmOpen = false; vm.enqueueLinks(detectedLinks) }) { Text("Queue All (Default Mode)") }
                TextButton(onClick = { multiConfirmOpen = false; vm.enqueueLinks(detectedLinks, asZip = true) }) { Text("Queue All as ZIP") }
                TextButton(onClick = { val first = detectedLinks.firstOrNull(); multiConfirmOpen = false; first?.let { vm.load(it.original) } }) { Text("Open First in Explore") }
            }
        }
    )
    if (linkSheetOpen) {
        ModalBottomSheet(onDismissRequest = { linkSheetOpen = false }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Change link", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Public MEGA link or pasted chat text") }, minLines = 2, maxLines = 4)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { text = clipboardLink.orEmpty() }, enabled = clipboardLink != null) { Text("Paste link") }
                    Button(onClick = { processLinkText(text); linkSheetOpen = false }, enabled = !loading) { Text("Open / Queue") }
                }
                if (clipboardLink != null && clipboardLink != tree?.link?.original) Text("Link detected in clipboard", style = MaterialTheme.typography.bodySmall)
                Text("Recent links", style = MaterialTheme.typography.titleMedium)
                LazyColumn(Modifier.heightIn(max = 240.dp)) {
                    items(recent.distinctBy { it.link }, key = { QueueIdentity.lazy("sheet_recent", it.link) }) { item ->
                        ListItem(headlineContent = { Text(item.link, maxLines = 2, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.clickable { text = item.link; vm.load(item.link); linkSheetOpen = false })
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (tree == null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(R.drawable.ic_mega_brand), "MEGA", Modifier.padding(top = 18.dp))
                    OutlinedTextField(text, { text = it }, Modifier.weight(1f).heightIn(min = 64.dp, max = 110.dp), label = { Text("MEGA link or chat text") }, minLines = 2, maxLines = 3)
                    IconButton(onClick = { text = clipboardLink.orEmpty() }, enabled = clipboardLink != null) { Icon(Icons.Default.ContentPaste, "Paste") }
                }
                Button(onClick = { processLinkText(text) }, enabled = !loading, modifier = Modifier.fillMaxWidth()) { Text("Open / Queue") }
                if (clipboardLink != null) AssistChip(onClick = { text = clipboardLink.orEmpty() }, label = { Text("Mega link in clipboard") }, leadingIcon = { Icon(Icons.Default.ContentPaste, null) })
                if (loading) { Row { ContainedLoadingIndicator(); Text(phase, Modifier.padding(12.dp)) } }
                error?.let { message -> Row { Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error); TextButton(onClick = { vm.load(text) }) { Text("Retry") } } }
            }
            Text("Recent links", Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.titleMedium)
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                items(recent.distinctBy { it.link }, key = { QueueIdentity.lazy("recent", it.link) }) { item ->
                    ListItem(headlineContent = { Text(item.link, maxLines = 2, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.clickable { text = item.link; vm.load(text) })
                }
            }
        } else {
            val t = tree!!
            TopAppBar(
                title = { Text(node?.name?.ifBlank { "MEGA folder" } ?: "MEGA link", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                actions = {
                    IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) query = "" }) { Icon(if (searchOpen) Icons.Default.Close else Icons.Default.Search, "Search files") }
                    IconButton(onClick = { linkSheetOpen = true }) { Icon(Icons.Default.Link, "Change link") }
                }
            )
            if (clipboardLink != null && clipboardLink != t.link.original) {
                AssistChip(onClick = { text = clipboardLink.orEmpty(); linkSheetOpen = true }, label = { Text("Mega link in clipboard") }, leadingIcon = { Icon(Icons.Default.ContentPaste, null) }, modifier = Modifier.padding(horizontal = 16.dp))
            }
            if (searchOpen) OutlinedTextField(query, { query = it }, label = { Text("Search") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            error?.let { message -> Row(Modifier.padding(horizontal = 16.dp)) { Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error); TextButton(onClick = { vm.load(text) }) { Text("Retry") } } }
            val node = t.node(current)
            val visible = if (node?.folder == true) t.children(node.id) else listOfNotNull(node)
            val filtered by produceState(initialValue = emptyList<MegaNode>(), t, current, query, sort) {
                value = withContext(Dispatchers.Default) {
                    visible.distinctBy { it.id }.filter { it.name.contains(query, ignoreCase = true) }.let { list -> when (sort) {
                        "Size" -> list.sortedByDescending { t.recursiveSize(it.id) }
                        "Type" -> list.sortedWith(compareByDescending<MegaNode> { it.folder }.thenBy { it.name.lowercase() })
                        else -> list.sortedBy { it.name.lowercase() }
                    } }
                }
            }
            val crumbs = remember(current, t) {
                val path = mutableListOf<MegaNode>(); var cursor = t.node(current); val seen = mutableSetOf<String>()
                while (cursor != null && seen.add(cursor.id)) {
                    path.add(cursor)
                    if (cursor.id == t.rootId) break
                    val parentId = cursor.parent; cursor = t.node(parentId)
                }
                path.reversed()
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                crumbs.forEachIndexed { index, crumb ->
                    if (index > 0) Text(" / ", Modifier.padding(top = 12.dp))
                    TextButton(onClick = { vm.setBrowserFolder(crumb.id) }) { Text(crumb.name.ifBlank { "Root" }, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                }
            }
            ConnectedChoices(listOf("Name", "Size", "Type"), sort) { sort = it }
            val browserList = rememberLazyListState()
            Box(Modifier.weight(1f)) {
              LazyColumn(Modifier.fillMaxSize(), state = browserList) {
                items(filtered, key = { QueueIdentity.lazy(if (it.folder) "folder" else "file", it.id) }) { item ->
                    ListItem(
                        headlineContent = { Text(item.name.ifBlank { "Unnamed" }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(if (item.folder) "${DownloadText.count(t.children(item.id).size, "item")} · ${formatSize(t.recursiveSize(item.id))}" else formatSize(item.size), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Icon(if (item.folder) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                        trailingContent = { Row {
                            Checkbox(item.id in selected, { selected = if (it) selected + item.id else selected - item.id })
                            if (item.folder) {
                                var folderMenu by remember(item.id) { mutableStateOf(false) }
                                Box {
                                    IconButton(onClick = { folderMenu = true }) { Icon(Icons.Default.MoreVert, "Folder actions") }
                                    DropdownMenu(expanded = folderMenu, onDismissRequest = { folderMenu = false }) {
                                        DropdownMenuItem(text = { Text("Download folder") }, onClick = { folderMenu = false; enqueue(setOf(item.id)) })
                                        DropdownMenuItem(text = { Text("Download folder as ZIP") }, onClick = { folderMenu = false; enqueue(setOf(item.id), true) })
                                    }
                                }
                            } else {
                                if (LocalMegaStreamServer.isStreamable(item.name)) IconButton(onClick = { streamFile(item, t) }) { Icon(Icons.Default.PlayArrow, "Stream") }
                                IconButton(onClick = { enqueue(setOf(item.id)) }) { Icon(Icons.Default.Download, "Download") }
                            }
                        } },
                        modifier = Modifier.clickable(enabled = item.folder) { vm.setBrowserFolder(item.id) }
                    )
                }
              }
              ScrollControls(browserList)
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${DownloadText.count(t.folderCount(current ?: t.rootId), "folder")} · ${DownloadText.count(t.fileCount(current ?: t.rootId), "file")} · ${formatSize(t.recursiveSize(current ?: t.rootId))}", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    SplitButtonLayout(
                        modifier = Modifier.fillMaxWidth(),
                        leadingButton = {
                            SplitButtonDefaults.LeadingButton(onClick = {
                                val selection = if (selected.isEmpty()) setOf(t.rootId) else selected
                                enqueue(selection, preferences.zipDefault && t.link.isFolder)
                            }) { Text(if (selected.isEmpty()) "Download All" else "Download (${selected.size})", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                        },
                        trailingButton = { SplitButtonDefaults.TrailingButton(checked = menu, onCheckedChange = { menu = it }) { Icon(Icons.Default.ArrowDropDown, "More") } }
                    )
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (selected.isEmpty()) {
                            DropdownMenuItem(text = { Text("Download Current Folder") }, onClick = { enqueue(setOf(current ?: t.rootId)); menu = false })
                            DropdownMenuItem(text = { Text("Download All as ZIP") }, onClick = { enqueue(setOf(t.rootId), true); menu = false })
                            DropdownMenuItem(text = { Text("Download Current Folder as ZIP") }, onClick = { enqueue(setOf(current ?: t.rootId), true); menu = false })
                            DropdownMenuItem(text = { Text("Select All") }, onClick = { selected = visible.map { it.id }.toSet(); menu = false })
                        } else {
                            DropdownMenuItem(text = { Text("Download Selected") }, onClick = { enqueue(selected); menu = false })
                            DropdownMenuItem(text = { Text("Download Selected as ZIP") }, onClick = { enqueue(selected, true); menu = false })
                            DropdownMenuItem(text = { Text("Invert Selection") }, onClick = { selected = visible.map { it.id }.toSet() - selected; menu = false })
                            DropdownMenuItem(text = { Text("Clear Selection") }, onClick = { selected = emptySet(); menu = false })
                        }
                    }
                }
            }
        }
    }
}
