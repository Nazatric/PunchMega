package com.punchmega.core.stream

import android.content.Context
import android.content.Intent
import com.punchmega.download.LocalStreamingService

/** Keeps the active localhost server reachable while the streaming foreground service runs. */
object LocalMegaStreamRuntime {
    @Volatile private var activeServer: LocalMegaStreamServer? = null

    @Synchronized fun install(server: LocalMegaStreamServer) {
        activeServer?.close()
        activeServer = server
    }

    @Synchronized fun stop() {
        activeServer?.close()
        activeServer = null
    }

    @Synchronized fun finished(server: LocalMegaStreamServer) {
        if (activeServer === server) activeServer = null
    }

    fun notifyConnections(context: Context, filename: String, count: Int) {
        runCatching {
            context.applicationContext.startService(
                Intent(context, LocalStreamingService::class.java)
                    .setAction(LocalStreamingService.ACTION_UPDATE)
                    .putExtra(LocalStreamingService.EXTRA_NAME, filename)
                    .putExtra(LocalStreamingService.EXTRA_CONNECTIONS, count)
            )
        }
    }

    fun startForeground(context: Context, filename: String) {
        val intent = Intent(context, LocalStreamingService::class.java)
            .setAction(LocalStreamingService.ACTION_START)
            .putExtra(LocalStreamingService.EXTRA_NAME, filename)
        androidx.core.content.ContextCompat.startForegroundService(context, intent)
    }
}
