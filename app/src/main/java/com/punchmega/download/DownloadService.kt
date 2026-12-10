package com.punchmega.download

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.punchmega.MainActivity
import com.punchmega.diagnostics.DebugLogger
import com.punchmega.core.mega.*
import com.punchmega.core.proxy.*
import com.punchmega.data.*
import java.io.FileOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.jsonPrimitive

class DownloadService : Service() {
    private val handler = CoroutineExceptionHandler { _, error -> DebugLogger.event("Service operation failed: ${error.javaClass.simpleName}: ${error.message}") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)
    private val jobs = mutableMapOf<Long, Job>()
    private val lock = Any()
    private val commandMutex = Mutex()
    private var activeCommands = 0
    private var latestStartId = 0
    private var slots = Semaphore(2)
    private var configured = false
    @Volatile private var transportPaused = false
    @Volatile private var autoResumeOnNetworkChange = true
    @Volatile private var networkNeedsResume = false
    @Volatile private var networkChangedSincePause = false
    @Volatile private var lastTransportSignature = 0
    private var reconnectJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val transportFailures = java.util.concurrent.atomic.AtomicInteger(0)
    private var threadsPerFile = 4
    private val api = MegaApi()
    private val dao by lazy { QueueDatabase.get(this).queue() }
    private val store by lazy { DownloadStore(this) }
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var wifiLock: WifiManager.WifiLock
    private var keepWakeLock = true
    private lateinit var cacheCleanup: Deferred<Unit>
    override fun onCreate() {
        super.onCreate()
        DebugLogger.event("Download service created")
        cacheCleanup = scope.async { cacheDir.listFiles()?.filter { it.name.startsWith("punchmega_zip_") && it.name.endsWith(".tmp") }?.forEach { it.delete() }; Unit }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW))
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PunchMega:DownloadWakeLock")
        val wifi = getSystemService(WIFI_SERVICE) as WifiManager
        val wifiMode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wifi.createWifiLock(wifiMode, "PunchMega:DownloadWifiLock")
        val connectivity = getSystemService(ConnectivityManager::class.java)
        lastTransportSignature = connectivity.activeNetwork?.let { network ->
            connectivity.getNetworkCapabilities(network)?.let(::transportSignature)
        } ?: 0
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (networkNeedsResume) {
                    networkChangedSincePause = true
                    reconnectJob?.cancel()
                }
            }
            override fun onAvailable(network: Network) {
                if (networkNeedsResume) {
                    networkChangedSincePause = true
                    scheduleAutoResume()
                }
            }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val signature = transportSignature(capabilities)
                if (lastTransportSignature != 0 && signature != lastTransportSignature && networkNeedsResume) networkChangedSincePause = true
                lastTransportSignature = signature
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) scheduleAutoResume()
            }
        }
        networkCallback = callback
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }
            .onFailure { DebugLogger.event("Network callback unavailable: ${it.javaClass.simpleName}") }
        scope.launch {
            SettingsRepository(this@DownloadService).data.collect { settings ->
                autoResumeOnNetworkChange = settings.autoResumeNetwork
                keepWakeLock = settings.keepWakeLock
                if (!autoResumeOnNetworkChange) { networkNeedsResume = false; networkChangedSincePause = false }
                val proxyManager = SmartProxyRuntime.manager
                if (proxyManager.configurationText() != settings.smartProxyConfig) proxyManager.setConfiguration(settings.smartProxyConfig)
                proxyManager.configure(settings.smartProxyEnabled, if (settings.smartProxyAlways) ProxyRoutingMode.ALWAYS else ProxyRoutingMode.ON_QUOTA)
                if (!autoResumeOnNetworkChange) stopIfIdle()
            }
        }
        scope.launch {
            SmartProxyRuntime.manager.wakeChannel.collect {
                val proxyManager = SmartProxyRuntime.manager
                val hasAvailableProxy = proxyManager.getProxySnapshot().any { it.bannedUntilEpochMs <= System.currentTimeMillis() }
                if (transportPaused && networkNeedsResume && proxyManager.state.value.enabled && hasAvailableProxy) {
                    DebugLogger.event("SmartProxy refreshed; resuming quota-paused transfers")
                    networkNeedsResume = false; networkChangedSincePause = false
                    transportPaused = false; transportFailures.set(0)
                    dao.resumeAll(false)
                    commandMutex.withLock { schedule() }
                }
            }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification("Preparing downloads", 0, 0, -1, 0.0)
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, notification)
        DebugLogger.event("Download service action=${intent?.action ?: "start"}")
        val id = intent?.getLongExtra("id", -1) ?: -1
        synchronized(lock) { activeCommands++; latestStartId = startId }
        scope.launch {
            try { commandMutex.withLock {
            when (intent?.action) {
                "pause", "cancel" -> {
                    val job = synchronized(lock) { jobs[id] }; job?.cancelAndJoin()
                    dao.get(id)?.let { entry ->
                        if (entry.status == "COMPLETED" || (entry.status == "PUBLISHING" && intent.action == "pause")) return@let
                        if (intent.action == "cancel") {
                            entry.uri?.let { store.delete(Uri.parse(it)) }; dao.deleteSegments(id)
                            dao.clearZipEntries(id); dao.clearArchiveItems(id)
                        }
                        val updated = entry.copy(status = if (intent.action == "cancel") "CANCELLED" else "PAUSED", uri = if (intent.action == "cancel") null else entry.uri, speed = 0.0)
                        dao.update(updated)
                        if (intent.action == "pause") showRecovery(updated) else getSystemService(NotificationManager::class.java).cancel((id + 100).toInt())
                    }
                }
                "pause_all", "cancel_all" -> {
                    networkNeedsResume = false; networkChangedSincePause = false
                    transportPaused = true
                    val running = synchronized(lock) { jobs.values.toList() }
                    running.forEach { it.cancelAndJoin() }
                    if (intent.action == "pause_all") dao.pauseAll() else {
                        cacheDir.listFiles()?.filter { it.name.startsWith("punchmega_zip_") && it.name.endsWith(".tmp") }?.forEach { it.delete() }
                        var after = 0L
                        while (true) {
                            val batch = dao.unfinishedPage(after)
                            if (batch.isEmpty()) break
                            for (entry in batch) {
                                after = entry.id
                                try {
                                    entry.uri?.let { store.delete(Uri.parse(it)) }; dao.deleteSegments(entry.id)
                                    dao.clearZipEntries(entry.id); dao.clearArchiveItems(entry.id)
                                    dao.update(entry.copy(status = "CANCELLED", uri = null, speed = 0.0))
                                } catch (e: Exception) { dao.update(entry.copy(status = "PAUSED", error = e.message ?: "Could not cancel")) }
                            }
                        }
                    }
                    updateLocks(false)
                }
                "resume_all", "retry_failed" -> {
                    networkNeedsResume = false; networkChangedSincePause = false
                    transportPaused = false; transportFailures.set(0)
                    dao.resumeAll(intent.action == "retry_failed")
                }
                "resume" -> dao.get(id)?.let {
                    networkNeedsResume = false; networkChangedSincePause = false
                    transportPaused = false; transportFailures.set(0)
                    if (it.status !in listOf("COMPLETED", "CANCELLED")) dao.update(it.copy(status = if (it.status == "PUBLISHING") "PUBLISHING" else "QUEUED", error = null))
                    getSystemService(NotificationManager::class.java).cancel((id + 100).toInt())
                }
            }
            schedule()
            } } finally {
                synchronized(lock) { activeCommands-- }
                stopIfIdle()
            }
        }
        return START_REDELIVER_INTENT
    }
    private suspend fun schedule() {
        cacheCleanup.await()
        if (!configured) {
            val settings = SettingsRepository(this).data.first()
            val files = if (settings.concurrency == 0) Runtime.getRuntime().availableProcessors().coerceIn(1, 4) else settings.concurrency.coerceIn(1, 4)
            threadsPerFile = if (settings.threads == 0) Runtime.getRuntime().availableProcessors().coerceIn(4, 12) else settings.threads
            keepWakeLock = settings.keepWakeLock
            slots = Semaphore(files); configured = true
        }
        if (transportPaused) { updateLocks(false); return }
        val pending = dao.pending().filter { synchronized(lock) { !jobs.containsKey(it.id) } }
        updateLocks(pending.isNotEmpty() || synchronized(lock) { jobs.isNotEmpty() })
        val prefetch = pending.mapNotNull { entry ->
            val link = MegaUrlParser.parse(entry.link)
            if (entry.saveMode == "file" && link?.isFolder == true) link.id to entry.nodeId else null
        }.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }.mapValues { (folder, handles) ->
            scope.async {
                try { api.prefetch(folder, handles) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { DebugLogger.event("Batch lookup failed: ${e.javaClass.simpleName}: ${e.message}") }
            }
        }
        val toStart = mutableListOf<Job>()
        synchronized(lock) {
            for (entry in pending) {
                if (!jobs.containsKey(entry.id)) {
                    val job = scope.launch(start = CoroutineStart.LAZY) {
                        try { slots.withPermit {
                            val link = MegaUrlParser.parse(entry.link)
                            if (entry.saveMode == "file" && link?.isFolder == true) prefetch[link.id]?.await()
                            transfer(entry.id)
                        } } finally {
                            synchronized(lock) { jobs.remove(entry.id); activeCommands++ }
                            scope.launch {
                                try { commandMutex.withLock { schedule() } }
                                finally { synchronized(lock) { activeCommands-- }; stopIfIdle() }
                            }
                        }
                    }
                    jobs[entry.id] = job
                    toStart.add(job)
                }
            }
        }
        toStart.forEach { it.start() }
    }
    private fun stopIfIdle() {
        val id = synchronized(lock) { if (jobs.isEmpty() && activeCommands == 0) latestStartId else null }
        val keepForReconnect = transportPaused && networkNeedsResume && autoResumeOnNetworkChange
        if (id != null) {
            updateLocks(false)
            if (!keepForReconnect) stopSelfResult(id)
        }
    }

    private fun transportSignature(capabilities: NetworkCapabilities): Int =
        (if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) 1 else 0) or
            (if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) 2 else 0) or
            (if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) 4 else 0)

    private fun scheduleAutoResume() {
        if (!autoResumeOnNetworkChange || !networkNeedsResume || !networkChangedSincePause) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(2_500L)
            val connectivity = getSystemService(ConnectivityManager::class.java)
            val network = connectivity.activeNetwork ?: return@launch
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return@launch
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) || !networkNeedsResume || !networkChangedSincePause || !autoResumeOnNetworkChange) return@launch
            DebugLogger.event("Network changed / reconnected; auto-resuming quota-paused transfers")
            networkNeedsResume = false
            networkChangedSincePause = false
            transportPaused = false
            transportFailures.set(0)
            dao.resumeAll(false)
            commandMutex.withLock { schedule() }
        }
    }
    private fun updateLocks(active: Boolean) {
        val hold = active && keepWakeLock
        if (hold) {
            if (!wakeLock.isHeld) wakeLock.acquire()
            if (!wifiLock.isHeld) wifiLock.acquire()
        } else {
            if (::wakeLock.isInitialized && wakeLock.isHeld) wakeLock.release()
            if (::wifiLock.isInitialized && wifiLock.isHeld) wifiLock.release()
        }
    }
    private suspend fun awaitNetwork() {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        fun online() = manager.activeNetwork?.let { manager.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } == true
        if (online()) return
        suspendCancellableCoroutine<Unit> { continuation ->
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (continuation.isActive) continuation.resume(Unit)
                    runCatching { manager.unregisterNetworkCallback(this) }
                }
            }
            try {
                manager.registerDefaultNetworkCallback(callback)
                continuation.invokeOnCancellation { runCatching { manager.unregisterNetworkCallback(callback) } }
            } catch (error: Exception) { if (continuation.isActive) continuation.resume(Unit) }
        }
    }
    private suspend fun transfer(id: Long) {
        var entry = dao.get(id) ?: return
        try {
            if (entry.status == "PUBLISHING") {
                val saved = entry.uri ?: error("Missing pending download URI")
                store.publish(Uri.parse(saved)); dao.update(entry.copy(status = "COMPLETED", downloaded = entry.total)); return
            }
            val integrityRetries = entry.error?.removePrefix("Integrity retry ")?.substringBefore('/')?.toIntOrNull() ?: 0
            entry = entry.copy(status = "ACTIVE", error = null); dao.update(entry)
            val link = MegaUrlParser.parse(entry.link) ?: error("Invalid saved link")
            val url = if (entry.saveMode == "file" && entry.total > 0) api.cdn(entry.nodeId, if (link.isFolder) link.id else null) else null
            val uri = entry.uri?.let(Uri::parse) ?: store.create(entry.name, entry.relativePath).also {
                entry = entry.copy(uri = it.toString()); dao.update(entry); DebugLogger.event("Created pending MediaStore uri=$it")
            }
            if (entry.saveMode == "zip") {
                // The ZIP writer truncates only an uncommitted tail and resumes after the last Room commit.
                val descriptor = contentResolver.openFileDescriptor(uri, "rw") ?: error("Cannot open pending archive")
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { stream ->
                    val samples = java.util.ArrayDeque<Pair<Long, Long>>(); var lastPersist = 0L
                    ZipDownloadWorker(this, dao, api, ::awaitNetwork).write(entry, stream.channel) { done, packed ->
                        val now = android.os.SystemClock.elapsedRealtime(); samples.addLast(now to done)
                        while (samples.size > 1 && now - samples.first().first > 2000) samples.removeFirst()
                        val first = samples.first(); val speed = if (now > first.first) (done - first.second).coerceAtLeast(0) * 1000.0 / (now - first.first) else 0.0
                        entry = entry.copy(downloaded = done, packedFiles = packed, speed = speed)
                        if (lastPersist == 0L || now - lastPersist >= 250 || packed == entry.totalFiles) {
                            dao.update(entry); lastPersist = now
                            getSystemService(NotificationManager::class.java).notify(1, notification(entry.name, done, entry.total, entry.id, speed, "$packed/${entry.totalFiles} files packed"))
                        }
                    }
                }
            } else if (url != null) {
                val key = MegaCrypto.unpack(MegaCrypto.decode(entry.nodeKey))
                val pfd = contentResolver.openFileDescriptor(uri, "rw") ?: error("Cannot open pending download")
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { stream -> stream.channel.use { channel ->
                    val oldSegments = dao.segments(id)
                    var segmented = oldSegments.isNotEmpty() || (entry.total > 4L * 1024 * 1024 && threadsPerFile > 1)
                    if (segmented) {
                        var segments = if (oldSegments.isNotEmpty()) oldSegments else SegmentedDownloader.ranges(entry.total, threadsPerFile).map { range ->
                            DownloadSegment(id, range.index, range.start, range.end, entry.downloaded.coerceIn(range.start, range.end))
                        }.also { dao.saveSegments(it) }
                        DebugLogger.event("Download $id using ${segments.size} segments: ${segments.joinToString { "${it.start}-${it.end - 1}" }}")
                        val updateLock = Mutex()
                        var lastPersist = 0L
                        val samples = java.util.ArrayDeque<Pair<Long, Long>>()
                        try {
                            if (channel.size() < entry.total) {
                                try { if (channel.write(java.nio.ByteBuffer.wrap(byteArrayOf(0)), entry.total - 1) != 1) throw RangeUnsupportedException() }
                                catch (e: java.io.IOException) { throw RangeUnsupportedException() }
                                catch (e: UnsupportedOperationException) { throw RangeUnsupportedException() }
                            }
                            var transferUrl: String = requireNotNull(url)
                            TransferRetry.execute(
                                operation = { SegmentedDownloader().download(transferUrl, channel, entry.total, key, segments.map { SegmentRange(it.index, it.start, it.end, it.offset) }) { index, offset ->
                                updateLock.withLock {
                                    val previous = segments.first { it.index == index }
                                    segments = segments.map { if (it.index == index) it.copy(offset = offset) else it }
                                    val done = segments.sumOf { it.offset - it.start }
                                    val now = android.os.SystemClock.elapsedRealtime()
                                    samples.addLast(now to done)
                                    while (samples.size > 1 && now - samples.first().first > 2000) samples.removeFirst()
                                    val first = samples.first()
                                    val speed = if (now > first.first) ((done - first.second).coerceAtLeast(0) * 1000.0 / (now - first.first)) else 0.0
                                    entry = entry.copy(downloaded = done, speed = speed)
                                    if (lastPersist == 0L || offset < previous.offset || now - lastPersist >= 250 || done == entry.total) {
                                        dao.saveSegments(segments); dao.update(entry); lastPersist = now
                                        getSystemService(NotificationManager::class.java).notify(1, notification(entry.name, done, entry.total, id, speed))
                                    }
                                }
                            } },
                                onRetry = { awaitNetwork(); transferUrl = api.cdn(entry.nodeId, if (link.isFolder) link.id else null, forceRefresh = true) },
                                shouldRetry = { it !is RangeUnsupportedException }
                            )
                        } catch (e: RangeUnsupportedException) {
                            DebugLogger.event("Download $id: range unsupported, restarting sequentially")
                            segmented = false
                        } finally {
                            withContext(NonCancellable) { updateLock.withLock { dao.saveSegments(segments); dao.update(entry) } }
                        }
                        if (!segmented) {
                            entry = entry.copy(downloaded = 0, speed = 0.0); dao.update(entry)
                            dao.deleteSegments(id)
                            channel.truncate(0); channel.position(0)
                        }
                    }
                    if (!segmented) {
                        val samples = java.util.ArrayDeque<Pair<Long, Long>>()
                        var lastPersist = 0L
                        var transferUrl: String = requireNotNull(url)
                        TransferRetry.execute(
                            operation = { MegaStreamDownloader().download(transferUrl, channel, entry.downloaded, entry.total, key) { offset ->
                            val now = android.os.SystemClock.elapsedRealtime()
                            samples.addLast(now to offset)
                            while (samples.size > 1 && now - samples.first().first > 2000) samples.removeFirst()
                            val first = samples.first()
                            val speed = if (now > first.first) (offset - first.second).coerceAtLeast(0) * 1000.0 / (now - first.first) else 0.0
                            entry = entry.copy(downloaded = offset, speed = speed)
                            if (lastPersist == 0L || now - lastPersist >= 250 || offset == entry.total) {
                                dao.update(entry); lastPersist = now
                                getSystemService(NotificationManager::class.java).notify(1, notification(entry.name, offset, entry.total, entry.id, speed))
                            }
                        } },
                            onRetry = { awaitNetwork(); transferUrl = api.cdn(entry.nodeId, if (link.isFolder) link.id else null, forceRefresh = true) }
                        )
                    }
                } }

            }
            if (entry.saveMode == "file" && SettingsRepository(this).data.first().verifyIntegrity) {
                val keyBytes = MegaCrypto.decode(entry.nodeKey)
                require(keyBytes.size == 32) { "Invalid MEGA file key for integrity verification" }
                entry = entry.copy(status = "VERIFYING", error = null); dao.update(entry)
                DebugLogger.event("Verifying MEGA MAC for download $id")
                val computed = contentResolver.openInputStream(uri)?.use { input -> MegaMacVerifier.calculate(input, entry.total, keyBytes) }
                    ?: error("Could not read pending file for integrity verification")
                val expected = keyBytes.copyOfRange(24, 32)
                if (!java.security.MessageDigest.isEqual(expected, computed)) {
                    DebugLogger.event("MEGA MAC mismatch for download $id expected=${expected.joinToString("") { "%02x".format(it) }} computed=${computed.joinToString("") { "%02x".format(it) }}")
                    throw MegaMacMismatchException(expected, computed)
                }
                DebugLogger.event("MEGA MAC verified for download $id")
            }
            entry = entry.copy(status = "PUBLISHING", downloaded = entry.total); dao.update(entry)
            store.publish(uri); dao.update(entry.copy(status = "COMPLETED")); transportFailures.set(0); dao.deleteSegments(id); DebugLogger.event("Download $id published uri=$uri")
        } catch (e: CancellationException) {
            DebugLogger.event("Download $id interrupted")
            withContext(NonCancellable) { dao.update(entry.copy(status = if (entry.status == "PUBLISHING") "PUBLISHING" else "PAUSED", speed = 0.0)) }
            throw e
        } catch (e: MegaMacMismatchException) {
            DebugLogger.event("Integrity failure for download $id expected=${e.expectedHex} computed=${e.computedHex}")
            if (entry.saveMode == "file" && integrityRetries < 2) {
                entry.uri?.let { saved -> contentResolver.openFileDescriptor(Uri.parse(saved), "rwt")?.use { } }
                dao.deleteSegments(id)
                val retry = entry.copy(status = "QUEUED", downloaded = 0L, speed = 0.0, error = "Integrity retry ${integrityRetries + 1}/2")
                dao.update(retry)
                val link = MegaUrlParser.parse(entry.link)
                runCatching { api.invalidateCdn(entry.nodeId, if (link?.isFolder == true) link.id else null) }
                DebugLogger.event("Retrying corrupted file $id from byte zero, attempt ${integrityRetries + 1}/2")
                transfer(id)
            } else {
                val failed = entry.copy(status = "FAILED", speed = 0.0, error = "Integrity check failed (corrupted transfer) — tap Retry")
                dao.update(failed); showRecovery(failed)
            }
        } catch (e: Exception) {
            DebugLogger.event("Download $id paused: ${e.javaClass.simpleName}: ${e.message}")
            entry = entry.copy(status = if (entry.status == "PUBLISHING") "PUBLISHING" else if (e is QuotaExceededException) "QUOTA" else "PAUSED", speed = 0.0, error = e.message ?: "Download failed")
            dao.update(entry)
            showRecovery(entry)
            if (e is QuotaExceededException) pauseOtherTransfersForQuota(id)
            else if (e is java.io.IOException && e !is MegaApiException && transportFailures.incrementAndGet() >= 5) pauseForTransport(id)
        }
    }
    private fun pauseOtherTransfersForQuota(excludedId: Long) {
        pauseAllForFailure(excludedId, "QUOTA", QuotaExceededException().message ?: "Quota reached")
    }
    private fun pauseForTransport(excludedId: Long) {
        pauseAllForFailure(excludedId, "PAUSED", "Connection failed repeatedly. Check your network, then tap Resume.")
    }
    private fun pauseAllForFailure(excludedId: Long, status: String, reason: String) {
        transportPaused = true
        networkNeedsResume = status == "QUOTA" || reason.contains("Connection failed", ignoreCase = true)
        networkChangedSincePause = false
        synchronized(lock) { activeCommands++ }
        scope.launch {
            try {
                commandMutex.withLock {
                    dao.pauseQueued(status, reason)
                    dao.get(excludedId)?.let { item -> if (item.status !in listOf("COMPLETED", "CANCELLED", "PUBLISHING")) dao.update(item.copy(status = status, speed = 0.0, error = reason)) }
                    val others = synchronized(lock) { jobs.filterKeys { it != excludedId }.toList() }
                    others.forEach { (_, job) -> job.cancelAndJoin() }
                    others.forEach { (id, _) ->
                        dao.get(id)?.let { item ->
                            if (item.status !in listOf("COMPLETED", "CANCELLED", "PUBLISHING")) {
                                val paused = item.copy(status = status, speed = 0.0, error = reason)
                                dao.update(paused); showRecovery(paused)
                            }
                        }
                    }
                }
            } finally {
                synchronized(lock) { activeCommands-- }
                stopIfIdle()
            }
        }
    }
    private fun showRecovery(entry: DownloadEntry) {
        fun actionIntent(action: String, request: Int): PendingIntent {
            val intent = Intent(this, DownloadService::class.java).setAction(action).putExtra("id", entry.id)
            return PendingIntent.getForegroundService(this, request, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val notification = NotificationCompat.Builder(this, "downloads")
            .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(entry.name)
            .setContentText(entry.error ?: "Download paused")
            .setStyle(NotificationCompat.BigTextStyle().bigText(entry.error ?: "Download paused"))
            .addAction(android.R.drawable.ic_media_play, "Resume", actionIntent("resume", (entry.id * 2 + 10000).toInt()))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", actionIntent("cancel", (entry.id * 2 + 10001).toInt()))
            .setAutoCancel(true).build()
        getSystemService(NotificationManager::class.java).notify((entry.id + 100).toInt(), notification)
    }
    private fun notification(name: String, done: Long, total: Long, id: Long, speed: Double, detail: String? = null): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val eta = if (speed > 0 && total > done) DownloadText.eta(((total - done) / speed).toLong()) else null
        val body = if (total > 0) buildString {
            append("${(done.toDouble() * 100 / total).toInt()}% · ${"%.2f".format(speed / 1048576)} MB/s")
            eta?.let { append(" · "); append(it) }
            detail?.let { append(" · "); append(it) }
        } else detail ?: "Preparing"
        val builder = NotificationCompat.Builder(this, "downloads").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(name).setContentText(body).setContentIntent(open).setOngoing(true)
            .setProgress(100, if (total > 0) (done.toDouble() * 100 / total).toInt() else 0, total <= 0)
        if (id >= 0) {
            fun actionIntent(action: String, request: Int): PendingIntent = PendingIntent.getService(this, request, Intent(this, DownloadService::class.java).setAction(action).putExtra("id", id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            builder.addAction(android.R.drawable.ic_media_pause, "Pause", actionIntent("pause", (id * 2).toInt()))
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", actionIntent("cancel", (id * 2 + 1).toInt()))
        }
        return builder.build()
    }
    override fun onTimeout(startId: Int, fgsType: Int) {
        DebugLogger.event("Foreground data-sync time limit reached")
        scope.cancel()
        stopSelf()
    }
    override fun onDestroy() {
        DebugLogger.event("Download service destroyed")
        reconnectJob?.cancel()
        networkCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        scope.cancel()
        if (::wakeLock.isInitialized && wakeLock.isHeld) wakeLock.release()
        if (::wifiLock.isInitialized && wifiLock.isHeld) wifiLock.release()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
