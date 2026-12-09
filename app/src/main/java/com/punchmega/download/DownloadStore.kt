package com.punchmega.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.punchmega.core.mega.SavePathSanitizer

class DownloadStore(private val context: Context) {
    fun create(name: String, relativePath: String): Uri {
        val safeName = uniqueName(SavePathSanitizer.component(name), relativePath)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, if (name.endsWith(".zip", ignoreCase = true)) "application/zip" else "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot create download")
    }
    private fun uniqueName(name: String, relativePath: String): String {
        fun exists(candidate: String): Boolean = context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(candidate, relativePath), null
        )?.use { it.moveToFirst() } == true
        if (!exists(name)) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot); val extension = name.substring(dot)
        var suffix = 1
        while (true) {
            val candidate = "${base.take(68)} ($suffix)$extension"
            if (!exists(candidate)) return candidate
            suffix++
        }
    }
    fun publish(uri: Uri) {
        val count = context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        check(count == 1) { "Could not publish download" }
    }
    fun delete(uri: Uri) { context.contentResolver.delete(uri, null, null) }
}
