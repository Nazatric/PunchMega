package com.punchmega.download

import java.io.IOException
import com.punchmega.core.mega.SavePathSanitizer
import com.punchmega.core.mega.QuotaExceededException
import com.punchmega.core.proxy.SmartProxyRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

object TransferRetry {
    val backoffMillis = listOf(2_000L, 4_000L, 8_000L, 15_000L, 20_000L)

    suspend fun <T> execute(
        operation: suspend () -> T,
        onRetry: suspend (attempt: Int) -> Unit,
        shouldRetry: (IOException) -> Boolean = { it !is QuotaExceededException },
        wait: suspend (Long) -> Unit = { millis -> withTimeoutOrNull(millis) { SmartProxyRuntime.manager.wakeChannel.first() } }
    ): T {
        var retries = 0
        while (true) {
            try { return operation() }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: IOException) {
                if (!shouldRetry(error) || retries >= backoffMillis.size) throw error
                wait(backoffMillis[retries])
                retries++
                onRetry(retries)
            }
        }
    }
}

object DownloadText {
    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_073_741_824L -> "%.2f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> "%.2f MB".format(bytes / 1_048_576.0)
        bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }
    fun count(value: Int, singular: String): String = "$value ${if (value == 1) singular else "${singular}s"}"
    fun friendlyError(message: String?, downloaded: Long): String {
        val source = message.orEmpty()
        val cause = when {
            source.contains("timeout", true) -> "Connection timed out"
            source.contains("403") || source.contains("410") || source.contains("expired", true) -> "The download link expired"
            source.contains("offline", true) || source.contains("network", true) -> "Network connection was lost"
            source.contains("quota", true) || source.contains("509") -> "Mega transfer quota reached"
            source.isBlank() -> "The transfer could not continue"
            else -> source.replaceFirstChar { it.uppercase() }
        }
        return "$cause — tap Resume to continue from ${formatSize(downloaded)}"
    }

    fun eta(totalSeconds: Long): String {
        val seconds = totalSeconds.coerceAtLeast(0)
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val remainder = seconds % 60
        return when {
            hours > 0 -> "%dh %02dm".format(hours, minutes)
            minutes > 0 -> "%dm %02ds".format(minutes, remainder)
            else -> "${remainder}s"
        }
    }
}

object ZipArchiveName {
    fun forSelection(selectedFolder: String?, rootFolder: String?, pastedLink: String): String {
        val candidate = selectedFolder?.takeIf { it.isNotBlank() } ?: rootFolder
        val base = SavePathSanitizer.rootName(candidate, pastedLink)
        val bounded = buildString { base.codePoints().limit(76).forEach { appendCodePoint(it) } }
        return bounded + ".zip"
    }
}
