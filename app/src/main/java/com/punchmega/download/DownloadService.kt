package com.punchmega.download

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.punchmega.MainActivity
import com.punchmega.core.mega.*
import com.punchmega.data.*
import java.io.FileOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.jsonPrimitive

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<Long, Job>()
    private val lock = Any()
    private var slots = Semaphore(2)
    private var configured = false
    private val dao by lazy { QueueDatabase.get(this).queue() }
    private val store by lazy { DownloadStore(this) }
    private lateinit var wakeLock: PowerManager.WakeLock
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW))
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PunchMega:downloads")
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification("Preparing downloads", 0, 0)
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, notification)
        if (!wakeLock.isHeld) wakeLock.acquire(10 * 60 * 1000L)
        val id = intent?.getLongExtra("id", -1) ?: -1
        scope.launch {
            when (intent?.action) {
                "pause", "cancel" -> {
                    val job = synchronized(lock) { jobs[id] }; job?.cancelAndJoin()
                    dao.get(id)?.let { entry ->
                        if (intent.action == "cancel") entry.uri?.let { store.delete(Uri.parse(it)) }
                        dao.update(entry.copy(status = if (intent.action == "cancel") "CANCELLED" else "PAUSED", uri = if (intent.action == "cancel") null else entry.uri))
                    }
                }
                "resume" -> dao.get(id)?.let { if (it.status !in listOf("COMPLETED", "CANCELLED")) dao.update(it.copy(status = "QUEUED", error = null)) }
            }
            schedule()
        }
        return START_NOT_STICKY
    }
    private suspend fun schedule() {
        if (!configured) { slots = Semaphore(SettingsRepository(this).data.first().concurrency.coerceIn(1, 3)); configured = true }
        for (entry in dao.pending()) {
            synchronized(lock) {
                if (jobs[entry.id]?.isActive != true) {
                    val job = scope.launch(start = CoroutineStart.LAZY) {
                        try { slots.withPermit { transfer(entry.id) } } finally {
                            synchronized(lock) { jobs.remove(entry.id) }
                            if (synchronized(lock) { jobs.isEmpty() }) stopSelf()
                        }
                    }
                    jobs[entry.id] = job
                    job.start()
                }
            }
        }
        if (synchronized(lock) { jobs.isEmpty() }) stopSelf()
    }
    private suspend fun transfer(id: Long) {
        var entry = dao.get(id) ?: return
        try {
            entry = entry.copy(status = "ACTIVE", error = null); dao.update(entry)
            val uri = entry.uri?.let(Uri::parse) ?: store.create(entry.name, entry.relativePath).also {
                entry = entry.copy(uri = it.toString()); dao.update(entry)
            }
            val link = MegaUrlParser.parse(entry.link) ?: error("Invalid saved link")
            if (entry.total > 0) {
                val url = MegaApi().file(entry.nodeId, if (link.isFolder) link.id else null).getValue("g").jsonPrimitive.content
                val key = MegaCrypto.unpack(MegaCrypto.decode(entry.nodeKey))
                val pfd = contentResolver.openFileDescriptor(uri, "rw") ?: error("Cannot open pending download")
                pfd.use { descriptor -> FileOutputStream(descriptor.fileDescriptor).channel.use { channel ->
                    MegaStreamDownloader().download(url, channel, entry.downloaded, entry.total, key) { offset ->
                        entry = entry.copy(downloaded = offset); dao.update(entry)
                        getSystemService(NotificationManager::class.java).notify(1, notification(entry.name, offset, entry.total))
                    }
                } }
            }
            store.publish(uri); dao.update(entry.copy(status = "COMPLETED", downloaded = entry.total))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { dao.update(entry.copy(status = if (e is QuotaExceededException) "QUOTA" else "PAUSED", error = e.message ?: "Download failed")) }
    }
    private fun notification(name: String, done: Long, total: Long): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, "downloads").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("PunchMega").setContentText(name).setContentIntent(open).setOngoing(true)
            .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total <= 0).build()
    }
    override fun onDestroy() { scope.cancel(); if (::wakeLock.isInitialized && wakeLock.isHeld) wakeLock.release(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
