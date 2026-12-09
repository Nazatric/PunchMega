package com.punchmega.diagnostics

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object DebugLogger {
    @Volatile var enabled = false
    @Volatile private var context: Context? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private const val path = "Download/PunchMega/Logs/"
    private const val limit = 5L * 1024 * 1024
    fun initialize(app: Context) { context = app.applicationContext }
    fun event(message: String) { if (enabled) executor.execute { write(message) } }
    fun flush() { event("Log flushed") }
    fun crash(error: Throwable) {
        if (!enabled) return
        val buffer = StringWriter(); error.printStackTrace(PrintWriter(buffer))
        write("Uncaught exception\n$buffer")
    }
    private fun write(message: String) {
        val app = context ?: return
        synchronized(lock) {
            try {
                val prefs = app.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
                val resolver = app.contentResolver
                var uri = prefs.getString("uri", null)?.let(Uri::parse)
                val size = uri?.let { resolver.query(it, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } }
                if (uri == null || size == null || size >= limit) {
                    val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss-SSS", Locale.US).format(Date())
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, "punchmega_debug_$stamp.log")
                        put(MediaStore.Downloads.RELATIVE_PATH, path)
                        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
                    prefs.edit().putString("uri", uri.toString()).commit()
                }
                val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date())
                resolver.openFileDescriptor(uri, "wa")?.use { fd ->
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(android.os.ParcelFileDescriptor.dup(fd.fileDescriptor)).use { stream ->
                        stream.write("$stamp ${LogFormat.redact(message)}\n".toByteArray(Charsets.UTF_8)); stream.flush(); stream.fd.sync()
                    }
                }
            } catch (_: Exception) { /* Diagnostics must never crash the app. */ }
        }
    }
    fun clear() {
        val app = context ?: return
        executor.execute {
            synchronized(lock) {
                try {
                    val resolver = app.contentResolver
                    resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME), "${MediaStore.Downloads.RELATIVE_PATH} = ?", arrayOf(path), null)?.use { cursor ->
                        while (cursor.moveToNext()) {
                            if (cursor.getString(1).startsWith("punchmega_debug_")) resolver.delete(android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0)), null, null)
                        }
                    }
                    app.getSharedPreferences("diagnostics", Context.MODE_PRIVATE).edit().remove("uri").commit()
                } catch (_: Exception) { }
            }
        }
    }
}
