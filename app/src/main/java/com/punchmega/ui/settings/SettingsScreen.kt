package com.punchmega.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.punchmega.AppViewModel
import com.punchmega.ui.components.*
import com.punchmega.core.mega.MegaHttp
import com.punchmega.core.proxy.ProxyRoutingMode
import com.punchmega.core.proxy.SmartProxyRuntime
import com.punchmega.diagnostics.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(vm: AppViewModel) {
    val settings by vm.prefs.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val proxyManager = SmartProxyRuntime.manager
    val proxyState by proxyManager.state.collectAsStateWithLifecycle()
    val proxyTest by proxyManager.testProgress.collectAsStateWithLifecycle()
    var proxyEditorOpen by remember { mutableStateOf(false) }
    var proxyDraft by remember(settings.smartProxyConfig) { mutableStateOf(settings.smartProxyConfig) }
    var proxyBusy by remember { mutableStateOf(false) }
    var proxyNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(settings.smartProxyEnabled, settings.smartProxyConfig, settings.smartProxyAlways) {
        proxyManager.setConfiguration(settings.smartProxyConfig)
        proxyManager.configure(settings.smartProxyEnabled, if (settings.smartProxyAlways) ProxyRoutingMode.ALWAYS else ProxyRoutingMode.ON_QUOTA)
    }
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    var ignoresBattery by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) ignoresBattery = power.isIgnoringBatteryOptimizations(context.packageName)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun openBatterySettings() {
        try {
            context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:${context.packageName}")))
        } catch (_: Exception) {
            try { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { }
        }
    }
    if (proxyEditorOpen) AlertDialog(
        onDismissRequest = { proxyEditorOpen = false },
        title = { Text("Edit proxy list") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add one proxy or feed URL per line. Supports IP:PORT, HTTP(S), SOCKS4/5, and #PROXY_LIST_URL feeds.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(proxyDraft, { proxyDraft = it }, Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 180.dp), minLines = 3, maxLines = 5, placeholder = { Text("192.0.2.1:8080") })
            }
        },
        confirmButton = { TextButton(onClick = {
            proxyEditorOpen = false
            scope.launch { vm.settings.setSmartProxyConfig(proxyDraft); proxyManager.setConfiguration(proxyDraft) }
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { proxyEditorOpen = false }) { Text("Cancel") } }
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        SettingsGroup("Appearance") {
            ThemeChoices(settings.theme) { mode -> scope.launch { vm.settings.setTheme(mode) } }
            AnimatedVisibility(visible = settings.theme == "Dark" || (settings.theme == "System" && systemDark)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("OLED pure black", Modifier.weight(1f)); Switch(settings.oled, { scope.launch { vm.settings.setOled(it) } })
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Dynamic color", Modifier.weight(1f)); Switch(settings.dynamic, { scope.launch { vm.settings.setDynamic(it) } })
            }
        }
        SettingsGroup("Downloads & speed") {
            Text("Default mode")
            ConnectedChoices(listOf("Files", "ZIP"), if (settings.zipDefault) "ZIP" else "Files") { value -> scope.launch { vm.settings.setZipDefault(value == "ZIP") } }
            Text("Concurrent files")
            ConnectedChoices(listOf("1", "2", "3", "4", "Auto"), if (settings.concurrency == 0) "Auto" else settings.concurrency.toString()) { value -> scope.launch { vm.settings.setConcurrency(if (value == "Auto") 0 else value.toInt()) } }
            Text("Threads per file")
            ConnectedChoices(listOf("1", "4", "6", "8", "Max"), if (settings.threads == 0) "Max" else settings.threads.toString()) { value -> scope.launch { vm.settings.setThreads(if (value == "Max") 0 else value.toInt()) } }
            Text("Save location · Downloads/PunchMega", style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Auto-queue pasted/shared links"); Text("Skip Explore and queue using the default mode", style = MaterialTheme.typography.bodySmall) }
                Switch(settings.autoQueueLinks, { value -> scope.launch { vm.settings.setAutoQueueLinks(value) } })
            }
        }
        SettingsGroup("Quota recovery & SmartProxy") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Auto-resume after network change"); Text("Airplane Mode, VPN, Wi-Fi or cellular switch", style = MaterialTheme.typography.bodySmall) }
                Switch(settings.autoResumeNetwork, { value -> scope.launch { vm.settings.setAutoResumeNetwork(value) } })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Verify file integrity (MEGA MAC)"); Text("Check downloaded plaintext before publishing", style = MaterialTheme.typography.bodySmall) }
                Switch(settings.verifyIntegrity, { value -> scope.launch { vm.settings.setVerifyIntegrity(value) } })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("SmartProxy"); Text(proxyState.status, style = MaterialTheme.typography.bodySmall) }
                Switch(settings.smartProxyEnabled, { value -> scope.launch { vm.settings.setSmartProxyEnabled(value) } })
            }
            ConnectedChoices(listOf("On quota limit", "Always"), if (settings.smartProxyAlways) "Always" else "On quota limit") { value -> scope.launch { vm.settings.setSmartProxyAlways(value == "Always") } }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { proxyDraft = settings.smartProxyConfig; proxyEditorOpen = true }) { Text("Edit list") }
                TextButton(enabled = !proxyBusy, onClick = {
                    proxyBusy = true; proxyNotice = null
                    scope.launch {
                        proxyNotice = runCatching {
                            val result = proxyManager.refresh(force = true) { address ->
                                withContext(Dispatchers.IO) {
                                    MegaHttp.metadataClient.newCall(okhttp3.Request.Builder().url(address).get().build()).execute().use { response ->
                                        if (!response.isSuccessful) error("Feed HTTP ${response.code}")
                                        response.body?.string().orEmpty()
                                    }
                                }
                            }
                            "${result.successfulSources}/${result.totalSources} sources · ${result.proxyCount} proxies"
                        }.getOrElse { "Could not refresh proxy feeds: ${it.message ?: "network error"}" }
                        proxyBusy = false
                    }
                }) { Text(if (proxyBusy) "Refreshing" else "Refresh") }
                TextButton(enabled = !proxyBusy && proxyState.proxies.isNotEmpty(), onClick = {
                    proxyBusy = true; proxyNotice = null
                    scope.launch {
                        val result = runCatching {
                            proxyManager.testAllProxies { endpoint, timeout ->
                                withContext(Dispatchers.IO) {
                                    val request = okhttp3.Request.Builder().url("https://g.api.mega.co.nz/").get().build()
                                    proxyManager.clientFor(endpoint, timeout).newCall(request).execute().use { it.code !in setOf(407, 429, 509) }
                                }
                            }
                        }.getOrNull()
                        proxyNotice = result?.let { "Tested ${it.tested}/${it.total} · ${it.working} working · ${it.failed} failed" } ?: "Proxy test cancelled"
                        proxyBusy = false
                    }
                }) { Text(if (proxyBusy) "Testing" else "Test") }
            }
            if (proxyTest.total > 0 && proxyTest.tested < proxyTest.total) Text("Testing ${proxyTest.tested}/${proxyTest.total} · ${proxyTest.working} working · ${proxyTest.failed} failed", style = MaterialTheme.typography.bodySmall)
            proxyNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            TextButton(enabled = proxyState.proxies.any { it.working == true }, onClick = {
                val live = proxyManager.getProxySnapshot().filter { it.working == true }.mapTo(mutableSetOf()) { it.endpoint.normalizedKey }
                val updated = proxyManager.pruneDeadInline(live)
                scope.launch { vm.settings.setSmartProxyConfig(updated) }
                proxyNotice = "Removed non-working inline entries"
            }) { Text("Keep working only") }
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
