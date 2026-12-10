package com.punchmega.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.punchmega.core.stream.LocalMegaStreamRuntime

/** Foreground keep-alive and Stop control for an active localhost media stream. */
class LocalStreamingService : Service() {
    @Volatile private var filename = "media"
    @Volatile private var connections = 0

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Media streaming", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                LocalMegaStreamRuntime.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            ACTION_UPDATE -> {
                filename = intent.getStringExtra(EXTRA_NAME) ?: filename
                connections = intent.getIntExtra(EXTRA_CONNECTIONS, connections)
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
                return START_NOT_STICKY
            }
            else -> {
                filename = intent?.getStringExtra(EXTRA_NAME) ?: filename
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                } else startForeground(NOTIFICATION_ID, notification())
                return START_STICKY
            }
        }
    }

    private fun notification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.ic_media_play)
        .setContentTitle("Streaming ${filename.take(80)}")
        .setContentText("$connections active ${if (connections == 1) "connection" else "connections"}")
        .setOngoing(true)
        .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop stream", PendingIntent.getService(
            this, 7193, Intent(this, LocalStreamingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        ))
        .build()

    override fun onDestroy() {
        LocalMegaStreamRuntime.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.punchmega.stream.START"
        const val ACTION_UPDATE = "com.punchmega.stream.UPDATE"
        const val ACTION_STOP = "com.punchmega.stream.STOP"
        const val EXTRA_NAME = "stream_name"
        const val EXTRA_CONNECTIONS = "stream_connections"
        private const val CHANNEL_ID = "media_stream"
        private const val NOTIFICATION_ID = 2
    }
}
