package com.punchmega

import android.app.Application
import android.os.Build
import com.punchmega.data.SettingsRepository
import com.punchmega.diagnostics.DebugLogger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.catch

class PunchMegaApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onCreate() {
        super.onCreate()
        DebugLogger.initialize(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            DebugLogger.crash(error)
            previous?.uncaughtException(thread, error)
        }
        appScope.launch {
            SettingsRepository(this@PunchMegaApp).data.catch { emit(com.punchmega.data.Settings()) }.collect { settings ->
                val wasEnabled = DebugLogger.enabled
                DebugLogger.enabled = settings.debugLogging
                if (settings.debugLogging && !wasEnabled) {
                    val version = packageManager.getPackageInfo(packageName, 0).versionName
                    DebugLogger.event("Session started: version=$version api=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.firstOrNull()} files=${settings.concurrency} threads=${settings.threads}")
                }
            }
        }
    }
}
