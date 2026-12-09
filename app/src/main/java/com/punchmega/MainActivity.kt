package com.punchmega

import android.content.ClipboardManager
import android.Manifest
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable private fun Explore(vm: AppViewModel, incoming: String) {
    val tree by vm.tree.collectAsStateWithLifecycle(); val loading by vm.loading.collectAsStateWithLifecycle(); val phase by vm.phase.collectAsStateWithLifecycle(); val error by vm.error.collectAsStateWithLifecycle(); val recent by vm.recent.collectAsStateWithLifecycle()
    val context = LocalContext.current; val clipboard = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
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
    var current by remember(tree) { mutableStateOf(tree?.rootId) }
    var selected by remember(tree) { mutableStateOf(emptySet<String>()) }
    var query by remember { mutableStateOf("") }; var sort by remember { mutableStateOf("Name") }; var menu by remember { mutableStateOf(false) }
    val node = tree?.node(current)
    BackHandler(enabled = tree != null && current != tree?.rootId) { current = node?.parent ?: tree?.rootId }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(R.drawable.ic_mega_brand), "MEGA", Modifier.padding(top = 18.dp))
            OutlinedTextField(text, { text = it }, Modifier.weight(1f), label = { Text("Public Mega link") }, singleLine = true)
            IconButton(onClick = { text = runCatching { clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() }.getOrNull().orEmpty() }) { Icon(Icons.Default.ContentPaste, "Paste") }
        }
        Button(onClick = { vm.load(text) }, enabled = !loading, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text("Open link") }
        clipboardLink?.let { clip -> AssistChip(onClick = { text = clip }, label = { Text("Mega link in clipboard") }, leadingIcon = { Icon(Icons.Default.ContentPaste, null) }) }
        if (loading) { Row { ContainedLoadingIndicator(); Text(phase, Modifier.padding(12.dp)) } }
        error?.let { message -> Row { Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error); TextButton(onClick = { vm.load(text) }) { Text("Retry") } } }
        if (tree == null) {
            Text("Recent links", style = MaterialTheme.typography.titleMedium)
            LazyColumn { items(recent.distinctBy { it.link }, key = { QueueIdentity.lazy("recent", it.link) }) { item -> Text(item.link, Modifier.fillMaxWidth().clickable { text = item.link; vm.load(text) }.padding(vertical = 12.dp), maxLines = 2) } }
        } else {
            val t = tree!!; val visible = if (node?.folder == true) t.children(node.id) else listOfNotNull(node)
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
                    TextButton(onClick = { current = crumb.id }) { Text(crumb.name.ifBlank { "Root" }, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                }
            }
            OutlinedTextField(query, { query = it }, label = { Text("Search") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            ConnectedChoices(listOf("Name", "Size", "Type"), sort) { sort = it }
            val browserList = rememberLazyListState()
            Box(Modifier.weight(1f)) {
              LazyColumn(Modifier.fillMaxSize().padding(end = 24.dp), state = browserList) {
                items(filtered, key = { QueueIdentity.lazy(if (it.folder) "folder" else "file", it.id) }) { item ->
                    ListItem(headlineContent = { Text(item.name.ifBlank { "Unnamed" }, maxLines = 2, overflow = TextOverflow.Ellipsis) }, supportingContent = { Text(if (item.folder) "${t.children(item.id).size} items · ${formatSize(t.recursiveSize(item.id))}" else formatSize(item.size), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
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
                        modifier = Modifier.clickable(enabled = item.folder) { current = item.id })
                }
              }
              ScrollControls(browserList)
            }
            Text("${t.folderCount(current ?: t.rootId)} folders · ${t.fileCount(current ?: t.rootId)} files · ${formatSize(t.recursiveSize(current ?: t.rootId))}", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            Box {
                SplitButtonLayout(leadingButton = { SplitButtonDefaults.LeadingButton(onClick = { enqueue(if (selected.isEmpty()) setOf(t.rootId) else selected, preferences.zipDefault && t.link.isFolder) }) { Text(if (selected.isEmpty()) "Download All" else "Download (${selected.size})", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) } }, trailingButton = { SplitButtonDefaults.TrailingButton(checked = menu, onCheckedChange = { menu = it }) { Icon(Icons.Default.ArrowDropDown, "More") } })
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (selected.isEmpty()) "Download Current Folder" else "Download All") }, onClick = { enqueue(setOf(if (selected.isEmpty()) current ?: t.rootId else t.rootId)); menu = false })
                    DropdownMenuItem(text = { Text(if (selected.isEmpty()) "Download All as ZIP (Fast)" else "Download Selected as ZIP") }, onClick = { enqueue(if (selected.isEmpty()) setOf(t.rootId) else selected, true); menu = false })
                    DropdownMenuItem(text = { Text("Download Folder as ZIP") }, onClick = { enqueue(setOf(current ?: t.rootId), true); menu = false })
                    DropdownMenuItem(text = { Text("Invert Selection") }, onClick = { selected = visible.map { it.id }.toSet() - selected; menu = false })
                    DropdownMenuItem(text = { Text(if (selected.isEmpty()) "Select All in Folder" else "Clear Selection") }, onClick = { selected = if (selected.isEmpty()) visible.map { it.id }.toSet() else emptySet(); menu = false })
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
    val queueLogicalCount = when (filter) { "Active" -> summary.active; "Paused/Failed" -> summary.paused; "Done" -> summary.done; else -> summary.total }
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
      LazyColumn(Modifier.fillMaxSize().padding(end = 24.dp), state = queueList) {
        item(key = "downloads_header") {
            Text("Downloads", style = MaterialTheme.typography.headlineMedium)
            if (summary.total > 0) {
                Text("${summary.active} active · ${summary.completed}/${summary.total} done · ${"%.2f".format(summary.speed / 1048576)} MB/s", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(progress = { if (summary.bytes > 0) (summary.downloaded.toFloat() / summary.bytes).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { vm.action("pause_all", -1) }) { Text("Pause all", maxLines = 1, softWrap = false) }
                    TextButton(onClick = { vm.action("resume_all", -1) }) { Text("Resume all", maxLines = 1, softWrap = false) }
                    if (summary.paused > 0) TextButton(onClick = { vm.action("retry_failed", -1) }) { Text("Retry failed", maxLines = 1, softWrap = false) }
                    TextButton(onClick = { confirmCancel = true }) { Text("Cancel all", maxLines = 1, softWrap = false) }
                    TextButton(onClick = { vm.clearDone() }) { Text("Clear done", maxLines = 1, softWrap = false) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("All" to summary.total, "Active" to summary.active, "Paused/Failed" to summary.paused, "Done" to summary.done).forEach { (name, count) ->
                        FilterChip(selected = filter == name, onClick = { vm.setFilter(name) }, label = { Text("$name ($count)", maxLines = 1, softWrap = false) })
                    }
                }
                Row {
                    TextButton(enabled = page > 0, onClick = { vm.setPage(page - 1) }) { Text("Previous") }
                    Text("Page ${page + 1}", Modifier.padding(top = 12.dp))
                    TextButton(enabled = (page + 1) * 100 < when (filter) { "Active" -> summary.active; "Paused", "Paused/Failed" -> summary.paused; "Done" -> summary.done; else -> summary.total }, onClick = { vm.setPage(page + 1) }) { Text("Next") }
                }
            }
        }
        items(entries.distinctBy { it.id }, key = { QueueIdentity.lazy("download", it.id.toString()) }) { entry ->
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) { Column(Modifier.padding(16.dp)) {
                Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis); Text("${entry.status} · ${formatSize(entry.downloaded)} / ${formatSize(entry.total)}")
                if (entry.saveMode == "zip") Text("${entry.packedFiles} / ${entry.totalFiles} files packed", maxLines = 1, softWrap = false)
                if (entry.saveMode == "zip" && entry.status in listOf("PAUSED", "QUOTA")) Text("Resuming restarts this archive.", style = MaterialTheme.typography.bodySmall)
                if (entry.status == "ACTIVE" && entry.speed > 0) Text("${"%.2f".format(entry.speed / 1048576)} MB/s · ${((entry.total - entry.downloaded) / entry.speed).toLong()}s remaining")
                if (entry.status == "ACTIVE") LinearWavyProgressIndicator(progress = { if (entry.total > 0) (entry.downloaded.toFloat() / entry.total).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth())
                Text(entry.relativePath + entry.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                entry.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (entry.status in listOf("ACTIVE", "QUEUED")) TextButton(onClick = { vm.action("pause", entry.id) }) { Text("Pause") }
                    if (entry.status in listOf("PAUSED", "QUOTA")) TextButton(onClick = { vm.action("resume", entry.id) }) { Text(if (entry.status == "PAUSED" && entry.error != null) "Retry" else "Resume") }
                    if (entry.status !in listOf("COMPLETED", "CANCELLED")) TextButton(onClick = { vm.action("cancel", entry.id) }) { Text("Cancel") }
                    if (entry.status == "COMPLETED" && entry.uri != null) TextButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType(if (entry.saveMode == "zip") "application/zip" else "application/octet-stream")
                            .putExtra(Intent.EXTRA_STREAM, Uri.parse(entry.uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        try { context.startActivity(Intent.createChooser(send, "Share file")) } catch (_: android.content.ActivityNotFoundException) { Toast.makeText(context, "No sharing app available", Toast.LENGTH_SHORT).show() }
                    }) { Text("Share") }
                    if (entry.status == "COMPLETED") TextButton(onClick = {
                        val initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:${entry.relativePath.trimEnd('/')}")
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                        try { context.startActivity(intent) } catch (_: android.content.ActivityNotFoundException) { Toast.makeText(context, "No folder picker available", Toast.LENGTH_SHORT).show() }
                    }) { Text("Open Folder") }
                }
            } }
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
    val systemDark = isSystemInDarkTheme()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium); Text("Theme")
        ThemeChoices(settings.theme) { mode -> scope.launch { vm.settings.setTheme(mode) } }
        AnimatedVisibility(visible = settings.theme == "Dark" || (settings.theme == "System" && systemDark)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text("OLED pure black", Modifier.weight(1f)); Switch(settings.oled, { scope.launch { vm.settings.setOled(it) } }) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text("Dynamic color", Modifier.weight(1f)); Switch(settings.dynamic, { scope.launch { vm.settings.setDynamic(it) } }) }
        Text("Default download mode")
        ConnectedChoices(listOf("Files", "ZIP"), if (settings.zipDefault) "ZIP" else "Files") { value -> scope.launch { vm.settings.setZipDefault(value == "ZIP") } }
        Text("Concurrent files")
        ConnectedChoices(listOf("1", "2", "3", "4", "Auto"), if (settings.concurrency == 0) "Auto" else settings.concurrency.toString()) { value -> scope.launch { vm.settings.setConcurrency(if (value == "Auto") 0 else value.toInt()) } }
        Text("Threads per file")
        ConnectedChoices(listOf("1", "4", "6", "8", "Max"), if (settings.threads == 0) "Max" else settings.threads.toString()) { value -> scope.launch { vm.settings.setThreads(if (value == "Max") 0 else value.toInt()) } }
        Text("Changes apply to the next download session.", style = MaterialTheme.typography.bodySmall)
        Text("Save location: Downloads/PunchMega/<Folder or Link>")
        HorizontalDivider()
        Text("Diagnostics", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Enable debug logging", Modifier.weight(1f)); Switch(settings.debugLogging, { value -> scope.launch { vm.settings.setDebug(value) } })
        }
        AnimatedVisibility(settings.debugLogging) {
            Column {
                Text("Downloads/PunchMega/Logs/")
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { DebugLogger.flush() }) { Text("Flush log", maxLines = 1, softWrap = false) }
                    TextButton(onClick = { DebugLogger.clear() }) { Text("Clear logs", maxLines = 1, softWrap = false) }
                }
            }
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
