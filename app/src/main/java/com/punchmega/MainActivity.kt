package com.punchmega

import android.content.ClipboardManager
import android.Manifest
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.punchmega.download.DownloadText
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable
import com.punchmega.core.mega.*
import com.punchmega.data.*
import com.punchmega.diagnostics.DebugLogger
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow

class MainActivity : ComponentActivity() {
    private val incoming = mutableStateOf("")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge(); accept(intent)
        setContent { PunchApp(incoming.value) }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); accept(intent) }
    private fun accept(intent: Intent?) { incoming.value = when (intent?.action) { Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT); Intent.ACTION_VIEW -> intent.dataString; else -> null } ?: "" }
}

@Serializable private data object ExploreRoute
@Serializable private data object DownloadsRoute
@Serializable private data object SettingsRoute

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable fun PunchApp(incoming: String, vm: AppViewModel = viewModel()) {
    val settings by vm.prefs.collectAsStateWithLifecycle()
    val dark = when (settings.theme) { "Dark" -> true; "Light" -> false; else -> isSystemInDarkTheme() }
    val context = LocalContext.current
    var colors = if (settings.dynamic && Build.VERSION.SDK_INT >= 31) { if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) } else if (dark) darkColorScheme() else lightColorScheme()
    if (dark && settings.oled) colors = colors.copy(background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0F0F0F), surfaceContainer = Color(0xFF141414), surfaceContainerHigh = Color(0xFF191919))
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive()) {
        val nav = rememberNavController()
        val backStack by nav.currentBackStackEntryAsState()
        val tabs = listOf("Explore", "Downloads", "Settings")
        val icons = listOf(Icons.Default.Explore, Icons.Default.Download, Icons.Default.Settings)
        Scaffold(bottomBar = { NavigationBar(containerColor = MaterialTheme.colorScheme.surface) { tabs.forEachIndexed { index, label -> NavigationBarItem(selected = when (index) { 0 -> backStack?.destination?.hasRoute<ExploreRoute>() == true; 1 -> backStack?.destination?.hasRoute<DownloadsRoute>() == true; else -> backStack?.destination?.hasRoute<SettingsRoute>() == true }, onClick = {
            when (index) {
                0 -> nav.navigate(ExploreRoute) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
                1 -> nav.navigate(DownloadsRoute) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
                else -> nav.navigate(SettingsRoute) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
            }
        }, icon = { Icon(icons[index], null) }, label = { Text(label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }) } } }) { padding ->
            NavHost(navController = nav, startDestination = ExploreRoute, modifier = Modifier.padding(padding).fillMaxSize()) {
                composable<ExploreRoute> { Explore(vm, incoming) }
                composable<DownloadsRoute> { Downloads(vm) }
                composable<SettingsRoute> { SettingsScreen(vm) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable private fun Explore(vm: AppViewModel, incoming: String) {
    val tree by vm.tree.collectAsStateWithLifecycle(); val loading by vm.loading.collectAsStateWithLifecycle(); val phase by vm.phase.collectAsStateWithLifecycle(); val error by vm.error.collectAsStateWithLifecycle(); val recent by vm.recent.collectAsStateWithLifecycle()
    val context = LocalContext.current; val clipboard = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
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
    var clipboardLink by remember { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, clipboard) {
        fun detect() {
            val value = runCatching { clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() }.getOrNull()
            clipboardLink = value?.takeIf { MegaUrlParser.parse(it) != null }
        }
        val listener = ClipboardManager.OnPrimaryClipChangedListener { detect() }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) detect() }
        clipboard.addPrimaryClipChangedListener(listener); lifecycle.addObserver(observer); if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) detect()
        onDispose { clipboard.removePrimaryClipChangedListener(listener); lifecycle.removeObserver(observer) }
    }
    var text by remember { mutableStateOf(incoming) }; LaunchedEffect(incoming) { if (incoming.isNotBlank()) text = incoming }
    val current = browserFolder ?: tree?.rootId
    var selected by remember(tree) { mutableStateOf(emptySet<String>()) }
    var query by remember { mutableStateOf("") }; var searchOpen by remember { mutableStateOf(false) }; var linkSheetOpen by remember { mutableStateOf(false) }; var sort by remember { mutableStateOf("Name") }; var menu by remember { mutableStateOf(false) }
    val node = tree?.node(current)
    BackHandler(enabled = tree != null && current != tree?.rootId) { vm.setBrowserFolder(node?.parent ?: tree?.rootId) }
    if (linkSheetOpen) {
        ModalBottomSheet(onDismissRequest = { linkSheetOpen = false }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Change link", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Public Mega link") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { text = clipboardLink.orEmpty() }, enabled = clipboardLink != null) { Text("Paste link") }
                    Button(onClick = { vm.load(text); linkSheetOpen = false }, enabled = !loading) { Text("Open link") }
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
                    OutlinedTextField(text, { text = it }, Modifier.weight(1f), label = { Text("Public Mega link") }, singleLine = true)
                    IconButton(onClick = { text = clipboardLink.orEmpty() }, enabled = clipboardLink != null) { Icon(Icons.Default.ContentPaste, "Paste") }
                }
                Button(onClick = { vm.load(text) }, enabled = !loading, modifier = Modifier.fillMaxWidth()) { Text("Open link") }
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
                            } else IconButton(onClick = { enqueue(setOf(item.id)) }) { Icon(Icons.Default.Download, "Download") }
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable private fun Downloads(vm: AppViewModel) {
    val context = LocalContext.current
    val entries by vm.downloads.collectAsStateWithLifecycle()
    val summary by vm.summary.collectAsStateWithLifecycle()
    val filter by vm.downloadFilter.collectAsStateWithLifecycle()
    val page by vm.pageIndex.collectAsStateWithLifecycle()
    var queueScrubTarget by remember { mutableIntStateOf(-1) }
    var queueScrubOldId by remember { mutableStateOf<Long?>(null) }
    var queueScrubChangesPage by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }
    if (confirmCancel) AlertDialog(onDismissRequest = { confirmCancel = false }, title = { Text("Cancel all downloads?") }, text = { Text("Pending files will be deleted.") }, confirmButton = { TextButton(onClick = { confirmCancel = false; vm.action("cancel_all", -1) }) { Text("Cancel all") } }, dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("Keep") } })
    val queueList = rememberLazyListState()
    val queueLogicalCount = when (filter) { "Active" -> summary.active; "Paused", "Paused/Failed" -> summary.paused; "Done" -> summary.done; else -> summary.total }
    LaunchedEffect(page, entries.firstOrNull()?.id, queueScrubTarget) {
        val target = queueScrubTarget
        if (target >= 0 && target / 100 == page) {
            if (queueScrubChangesPage) snapshotFlow { entries.firstOrNull()?.id }.first { it != null && it != queueScrubOldId }
            queueList.scrollToItem((target % 100 + 1).coerceAtMost(entries.size))
            queueScrubTarget = -1
        }
    }
    fun scrollQueueTo(index: Int) {
        val target = index.coerceIn(0, (queueLogicalCount - 1).coerceAtLeast(0))
        queueScrubOldId = entries.firstOrNull()?.id
        queueScrubChangesPage = target / 100 != page
        queueScrubTarget = target
        vm.setPage(target / 100)
    }
    Box(Modifier.fillMaxSize().padding(16.dp)) {
      LazyColumn(Modifier.fillMaxSize(), state = queueList) {
        item(key = "downloads_header") {
            Text("Downloads", style = MaterialTheme.typography.headlineMedium)
            if (summary.total > 0) {
                Text("${summary.active} active · ${summary.completed}/${summary.total} done · ${"%.2f".format(summary.speed / 1048576)} MB/s", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(progress = { if (summary.bytes > 0) (summary.downloaded.toFloat() / summary.bytes).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { vm.action("pause_all", -1) }) { Text("Pause all", maxLines = 1, softWrap = false) }
                    TextButton(onClick = { vm.action("resume_all", -1) }) { Text("Resume all", maxLines = 1, softWrap = false) }
                    if (summary.paused > 0) TextButton(onClick = { vm.action("retry_failed", -1) }) { Text("Retry failed", maxLines = 1, softWrap = false) }
                    TextButton(onClick = { confirmCancel = true }) { Text("Cancel all", maxLines = 1, softWrap = false) }
                    TextButton(onClick = { vm.clearDone() }) { Text("Clear done", maxLines = 1, softWrap = false) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("All" to summary.total, "Active" to summary.active, "Paused" to summary.paused, "Done" to summary.done).forEach { (name, count) ->
                        FilterChip(selected = filter == name, onClick = { vm.setFilter(name) }, label = { Text("$name ($count)", maxLines = 1, softWrap = false) })
                    }
                }
                val filteredCount = when (filter) { "Active" -> summary.active; "Paused", "Paused", "Paused/Failed" -> summary.paused; "Done" -> summary.done; else -> summary.total }
                if (filteredCount > 100) Row {
                    TextButton(enabled = page > 0, onClick = { vm.setPage(page - 1) }) { Text("Previous") }
                    Text("Page ${page + 1}", Modifier.padding(top = 12.dp))
                    TextButton(enabled = (page + 1) * 100 < filteredCount, onClick = { vm.setPage(page + 1) }) { Text("Next") }
                }
            }
        }
        items(entries.distinctBy { it.id }, key = { QueueIdentity.lazy("download", it.id.toString()) }) { entry ->
            val status = when (entry.status) {
                "ACTIVE", "PUBLISHING" -> "Active"
                "QUEUED" -> "Queued"
                "PAUSED", "QUOTA" -> "Paused"
                "COMPLETED" -> "Done"
                else -> "Cancelled"
            }
            Card(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Surface(shape = MaterialTheme.shapes.small, color = if (entry.status == "PAUSED" || entry.status == "QUOTA") MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
                            Text(status, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("${formatSize(entry.downloaded)} / ${formatSize(entry.total)}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false)
                        if (entry.status == "ACTIVE" && entry.speed > 0) {
                            val eta = if (entry.total > entry.downloaded) DownloadText.eta(((entry.total - entry.downloaded) / entry.speed).toLong()) else "0s"
                            Text("${"%.1f".format(entry.speed / 1048576)} MB/s · $eta", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                    }
                    if (entry.status in listOf("ACTIVE", "PAUSED", "QUOTA", "QUEUED")) {
                        LinearWavyProgressIndicator(progress = { if (entry.total > 0) (entry.downloaded.toFloat() / entry.total).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth())
                    }
                    if (entry.saveMode == "zip") Text("${entry.packedFiles} / ${entry.totalFiles} files packed", style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false)
                    Text(entry.relativePath + entry.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    entry.error?.let { Text(DownloadText.friendlyError(it, entry.downloaded), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (entry.status in listOf("ACTIVE", "QUEUED")) FilledTonalButton(onClick = { vm.action("pause", entry.id) }) { Text("Pause", maxLines = 1, softWrap = false) }
                        if (entry.status in listOf("PAUSED", "QUOTA")) FilledTonalButton(onClick = { vm.action("resume", entry.id) }) { Text("Resume", maxLines = 1, softWrap = false) }
                        if (entry.status !in listOf("COMPLETED", "CANCELLED")) TextButton(onClick = { vm.action("cancel", entry.id) }) { Text("Cancel", maxLines = 1, softWrap = false) }
                        if (entry.status == "COMPLETED" && entry.uri != null) TextButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).setType(if (entry.saveMode == "zip") "application/zip" else "application/octet-stream")
                                .putExtra(Intent.EXTRA_STREAM, Uri.parse(entry.uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            try { context.startActivity(Intent.createChooser(send, "Share file")) } catch (_: android.content.ActivityNotFoundException) { Toast.makeText(context, "No sharing app available", Toast.LENGTH_SHORT).show() }
                        }) { Text("Share", maxLines = 1, softWrap = false) }
                        if (entry.status == "COMPLETED") TextButton(onClick = {
                            val initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:${entry.relativePath.trimEnd('/')}")
                            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                            try { context.startActivity(intent) } catch (_: android.content.ActivityNotFoundException) { Toast.makeText(context, "No folder picker available", Toast.LENGTH_SHORT).show() }
                        }) { Text("Open", maxLines = 1, softWrap = false) }
                    }
                }
            }
        }
      }
      ScrollControls(
          queueList,
          logicalCount = queueLogicalCount + 1,
          logicalIndex = (page * 100 + queueList.firstVisibleItemIndex).coerceAtMost(queueLogicalCount),
          onScrub = { scrollQueueTo((it - 1).coerceAtLeast(0)) },
          onTop = { scrollQueueTo(0) },
          onBottom = { scrollQueueTo((queueLogicalCount - 1).coerceAtLeast(0)) }
      )
    }
}
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable private fun SettingsScreen(vm: AppViewModel) {
    val settings by vm.prefs.collectAsStateWithLifecycle(); val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    var ignoresBattery by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) ignoresBattery = power.isIgnoringBatteryOptimizations(context.packageName) }
        lifecycle.addObserver(observer); onDispose { lifecycle.removeObserver(observer) }
    }
    fun openBatterySettings() {
        try {
            context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:${context.packageName}")))
        } catch (_: Exception) {
            try { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        SettingsGroup("Appearance") {
            ThemeChoices(settings.theme) { mode -> scope.launch { vm.settings.setTheme(mode) } }
            AnimatedVisibility(visible = settings.theme == "Dark" || (settings.theme == "System" && systemDark)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text("OLED pure black", Modifier.weight(1f)); Switch(settings.oled, { scope.launch { vm.settings.setOled(it) } }) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text("Dynamic color", Modifier.weight(1f)); Switch(settings.dynamic, { scope.launch { vm.settings.setDynamic(it) } }) }
        }
        SettingsGroup("Downloads & speed") {
            Text("Default mode")
            ConnectedChoices(listOf("Files", "ZIP"), if (settings.zipDefault) "ZIP" else "Files") { value -> scope.launch { vm.settings.setZipDefault(value == "ZIP") } }
            Text("Concurrent files")
            ConnectedChoices(listOf("1", "2", "3", "4", "Auto"), if (settings.concurrency == 0) "Auto" else settings.concurrency.toString()) { value -> scope.launch { vm.settings.setConcurrency(if (value == "Auto") 0 else value.toInt()) } }
            Text("Threads per file")
            ConnectedChoices(listOf("1", "4", "6", "8", "Max"), if (settings.threads == 0) "Max" else settings.threads.toString()) { value -> scope.launch { vm.settings.setThreads(if (value == "Max") 0 else value.toInt()) } }
            Text("Save location · Downloads/PunchMega", style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        SettingsGroup("Background & power") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Battery optimization")
                    Text(if (ignoresBattery) "Background activity is unrestricted" else "System may pause long transfers", style = MaterialTheme.typography.bodySmall)
                }
                FilledTonalButton(onClick = { openBatterySettings() }, enabled = !ignoresBattery) { Text(if (ignoresBattery) "Allowed" else "Allow") }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Keep active wake and Wi-Fi locks", Modifier.weight(1f))
                Switch(settings.keepWakeLock, { value -> scope.launch { vm.settings.setKeepWakeLock(value) } })
            }
        }
        SettingsGroup("Diagnostics") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Enable debug logging", Modifier.weight(1f))
                Switch(settings.debugLogging, { value -> scope.launch { vm.settings.setDebug(value) } })
            }
            AnimatedVisibility(settings.debugLogging) {
                Column {
                    Text("Downloads/PunchMega/Logs/", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { DebugLogger.flush() }) { Text("Flush log", maxLines = 1, softWrap = false) }
                        TextButton(onClick = { DebugLogger.clear() }) { Text("Clear logs", maxLines = 1, softWrap = false) }
                    }
                }
            }
        }
    }
}

@Composable private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

private fun formatSize(bytes: Long): String = when { bytes >= 1_073_741_824 -> "%.2f GB".format(bytes / 1_073_741_824.0); bytes >= 1_048_576 -> "%.2f MB".format(bytes / 1_048_576.0); bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0); else -> "$bytes B" }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable private fun ConnectedChoices(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { i, option ->
            ToggleButton(checked = selected == option, onCheckedChange = { onSelect(option) }, shapes = when (i) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }) { Text(option, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable private fun ThemeChoices(selected: String, onSelect: (String) -> Unit) {
    val modes = listOf("System", "Light", "Dark")
    val icons = listOf(Icons.Default.SettingsBrightness, Icons.Default.LightMode, Icons.Default.DarkMode)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        modes.forEachIndexed { i, mode ->
            ToggleButton(checked = mode == selected, onCheckedChange = { onSelect(mode) }, shapes = when (i) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                modes.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }) { Icon(icons[i], null); Spacer(Modifier.width(4.dp)); Text(mode, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable private fun BoxScope.ScrollControls(
    state: LazyListState,
    logicalCount: Int = state.layoutInfo.totalItemsCount,
    logicalIndex: Int = state.firstVisibleItemIndex,
    onScrub: ((Int) -> Unit)? = null,
    onTop: (() -> Unit)? = null,
    onBottom: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var trackHeight by remember { mutableIntStateOf(0) }
    var scrubJob by remember { mutableStateOf<Job?>(null) }
    val count = logicalCount
    val currentOnScrub = rememberUpdatedState(onScrub)
    LaunchedEffect(state.isScrollInProgress, dragging) {
        if (state.isScrollInProgress || dragging) visible = true else { delay(2000); visible = false }
    }
    if (count >= 25 && (visible || dragging)) {
        val tint = MaterialTheme.colorScheme.primary
        Canvas(Modifier.align(Alignment.CenterEnd).width(24.dp).fillMaxHeight().onSizeChanged { trackHeight = it.height }
            .pointerInput(count, trackHeight) {
                fun scrub(y: Float) {
                    if (trackHeight > 0) {
                        val index = ((y / trackHeight).coerceIn(0f, 1f) * (count - 1)).toInt()
                        val callback = currentOnScrub.value
                        if (callback != null) callback(index) else { scrubJob?.cancel(); scrubJob = scope.launch { state.scrollToItem(index) } }
                    }
                }
                detectDragGestures(onDragStart = { dragging = true; scrub(it.y) }, onDragEnd = { dragging = false }, onDragCancel = { dragging = false }) { change, _ -> scrub(change.position.y); change.consume() }
            }) {
                val thumb = 48.dp.toPx().coerceAtMost(size.height)
                val fraction = logicalIndex.toFloat() / (count - 1).coerceAtLeast(1)
                drawRoundRect(tint, topLeft = Offset(size.width - 8.dp.toPx(), (size.height - thumb) * fraction), size = Size(6.dp.toPx(), thumb), cornerRadius = CornerRadius(3.dp.toPx()))
            }
        Column(Modifier.align(Alignment.BottomEnd).padding(end = 28.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (logicalIndex > 0) SmallFloatingActionButton(onClick = { if (onTop != null) onTop() else scope.launch { state.scrollToItem(0) } }) { Icon(Icons.Default.KeyboardArrowUp, "Scroll to top") }
            if (logicalIndex < count - 1) SmallFloatingActionButton(onClick = { if (onBottom != null) onBottom() else scope.launch { state.scrollToItem(count - 1) } }) { Icon(Icons.Default.KeyboardArrowDown, "Scroll to bottom") }
        }
    }
}
