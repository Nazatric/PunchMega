package com.punchmega.download

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes progress callbacks emitted by concurrent archive entry downloads. */
internal class SerializedProgressReporter(
    private val update: suspend (downloadedBytes: Long, packedFiles: Int) -> Unit
) {
    private val mutex = Mutex()

    suspend fun report(downloadedBytes: Long, packedFiles: Int) {
        mutex.withLock { update(downloadedBytes, packedFiles) }
    }
}
