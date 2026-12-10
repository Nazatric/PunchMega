package com.punchmega.ui.downloads

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.punchmega.AppViewModel
import com.punchmega.ui.components.*
import com.punchmega.core.mega.MegaHttp
import com.punchmega.core.proxy.ProxyRoutingMode
import com.punchmega.core.proxy.SmartProxyRuntime
import com.punchmega.core.proxy.SmartProxyParser
import com.punchmega.core.proxy.SmartProxyManager
import com.punchmega.core.proxy.ProxyEndpoint
import com.punchmega.download.DownloadText
import com.punchmega.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable fun DownloadsScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by vm.prefs.collectAsStateWithLifecycle()
    val proxyManager = SmartProxyRuntime.manager
    val proxyState by proxyManager.state.collectAsStateWithLifecycle()
    LaunchedEffect(settings.smartProxyEnabled, settings.smartProxyConfig, settings.smartProxyAlways) {
        if (proxyManager.configurationText() != settings.smartProxyConfig) proxyManager.setConfiguration(settings.smartProxyConfig)
        proxyManager.configure(settings.smartProxyEnabled, if (settings.smartProxyAlways) ProxyRoutingMode.ALWAYS else ProxyRoutingMode.ON_QUOTA)
    }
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
        item(key = "quota_recovery_banner") {
            if (entries.any { it.status == "QUOTA" }) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("MEGA transfer quota reached", style = MaterialTheme.typography.titleSmall)
                            Text(if (settings.smartProxyEnabled) proxyState.status else "Wait for a network/IP change or enable SmartProxy", style = MaterialTheme.typography.bodySmall)
                        }
                        if (settings.smartProxyEnabled) TextButton(onClick = {
                            scope.launch {
                                runCatching {
                                    proxyManager.setConfiguration(settings.smartProxyConfig)
                                    val result = proxyManager.refresh(force = true) { address ->
                                        withContext(Dispatchers.IO) {
                                            MegaHttp.metadataClient.newCall(okhttp3.Request.Builder().url(address).get().build()).execute().use { response ->
                                                if (!response.isSuccessful) error("Feed HTTP ${response.code}")
                                                response.body?.string().orEmpty()
                                            }
                                        }
                                    }
                                    Toast.makeText(context, "${result.successfulSources}/${result.totalSources} sources · ${result.proxyCount} proxies", Toast.LENGTH_SHORT).show()
                                }.onFailure { Toast.makeText(context, "Proxy refresh failed", Toast.LENGTH_SHORT).show() }
                            }
                        }) { Text("Refresh proxies", maxLines = 1, softWrap = false) }
                    }
                }
            }
        }
        items(entries.distinctBy { it.id }, key = { QueueIdentity.lazy("download", it.id.toString()) }) { entry ->
            val status = when (entry.status) {
                "ACTIVE", "PUBLISHING" -> "Active"
                "VERIFYING" -> "Verifying integrity"
                "QUEUED" -> "Queued"
                "PAUSED", "QUOTA" -> "Paused"
                "FAILED" -> "Failed"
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
                        Surface(shape = MaterialTheme.shapes.small, color = if (entry.status in listOf("PAUSED", "QUOTA", "FAILED")) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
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
                    if (entry.status in listOf("ACTIVE", "PAUSED", "QUOTA", "QUEUED", "VERIFYING")) {
                        LinearWavyProgressIndicator(progress = { if (entry.total > 0) (entry.downloaded.toFloat() / entry.total).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth())
                    }
                    if (entry.saveMode == "zip") Text("${entry.packedFiles} / ${entry.totalFiles} files packed", style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false)
                    Text(entry.relativePath + entry.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    entry.error?.let { Text(DownloadText.friendlyError(it, entry.downloaded), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (entry.status in listOf("ACTIVE", "QUEUED")) FilledTonalButton(onClick = { vm.action("pause", entry.id) }) { Text("Pause", maxLines = 1, softWrap = false) }
                        if (entry.status in listOf("PAUSED", "QUOTA", "FAILED")) FilledTonalButton(onClick = { vm.action("resume", entry.id) }) { Text("Resume", maxLines = 1, softWrap = false) }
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
