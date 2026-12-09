package com.punchmega.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.punchmega.core.mega.SavePathSanitizer

class DownloadStore(private val context: Context) {
    fun create(name: String, relativePath: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, SavePathSanitizer.component(name))
            put(MediaStore.Downloads.MIME_TYPE, if (name.endsWith(".zip", ignoreCase = true)) "application/zip" else "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot create download")
    }
    fun publish(uri: Uri) {
        val count = context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        check(count == 1) { "Could not publish download" }
    }
    fun delete(uri: Uri) { context.contentResolver.delete(uri, null, null) }
}
