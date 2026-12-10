package com.punchmega.core.stream

import com.punchmega.core.mega.MegaCrypto
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import kotlin.concurrent.thread

/** Localhost-only HTTP byte-range decryptor for a single public MEGA media file. */
class LocalMegaStreamServer(
    private val size: Long,
    private val key: MegaCrypto.FileKey,
    filename: String,
    private val openEncryptedRange: (startInclusive: Long, endInclusive: Long) -> InputStream,
    private val idleStopMs: Long = DEFAULT_IDLE_STOP_MS,
    private val onConnectionCountChanged: (Int) -> Unit = {},
    private val onStopped: () -> Unit = {}
) : Closeable {
    private val safeFilename = sanitizeFilename(filename)
    private val token = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val stopped = AtomicBoolean(false)
    private val activeConnections = AtomicInteger(0)
    private val lastActivity = AtomicLong(System.currentTimeMillis())
    private val workers: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "punchmega-stream-client").apply { isDaemon = true }
    }
    @Volatile private var server: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null

    init { require(size >= 0L) }

    val port: Int get() = checkNotNull(server) { "Server is not started" }.localPort
    val url: String get() = "http://127.0.0.1:$port/stream/$token/${java.net.URLEncoder.encode(safeFilename, "UTF-8").replace("+", "%20")}"
    val activeCount: Int get() = activeConnections.get()

    @Synchronized fun start(): String {
        check(!stopped.get()) { "Server already stopped" }
        if (server == null) {
            server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            acceptThread = thread(name = "punchmega-stream-server", isDaemon = true) { acceptLoop() }
            thread(name = "punchmega-stream-idle-watch", isDaemon = true) {
                while (!stopped.get()) {
                    try { Thread.sleep(5_000L) } catch (_: InterruptedException) { return@thread }
                    if (activeConnections.get() == 0 && System.currentTimeMillis() - lastActivity.get() >= idleStopMs) close()
                }
            }
        }
        lastActivity.set(System.currentTimeMillis())
        return url
    }

    private fun acceptLoop() {
        while (!stopped.get()) {
            val client = try { server?.accept() ?: break } catch (_: SocketException) { break } catch (_: Exception) { if (!stopped.get()) continue else break }
            client.soTimeout = 30_000
            workers.execute { handle(client) }
        }
    }

    private fun handle(socket: Socket) {
        activeConnections.incrementAndGet()
        onConnectionCountChanged(activeConnections.get())
        try {
            socket.use { connection ->
                val input = BufferedInputStream(connection.getInputStream())
                val output = BufferedOutputStream(connection.getOutputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ', limit = 3)
                if (parts.size != 3 || parts[2] !in listOf("HTTP/1.0", "HTTP/1.1")) {
                    respond(output, 400, "Bad Request", emptyMap()); return
                }
                val method = parts[0]
                if (method != "GET" && method != "HEAD") {
                    respond(output, 405, "Method Not Allowed", mapOf("Allow" to "GET, HEAD")); return
                }
                val path = parts[1].substringBefore('?')
                val decodedPath = try { URLDecoder.decode(path, StandardCharsets.UTF_8.name()) } catch (_: Exception) { path }
                val expectedPath = "/stream/$token/$safeFilename"
                if (!constantTimeEquals(decodedPath, expectedPath)) {
                    val status = if (path.startsWith("/stream/")) 403 else 404
                    respond(output, status, if (status == 403) "Forbidden" else "Not Found", emptyMap()); return
                }
                val headers = linkedMapOf<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
                }
                val range = parseRange(headers["range"], size)
                if (range == RangeResult.Invalid) {
                    respond(output, 416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$size", "Accept-Ranges" to "bytes")); return
                }
                val selected = (range as? RangeResult.Valid)?.let { it.start..it.end }
                val start = selected?.first ?: 0L
                val end = selected?.last ?: (size - 1L)
                val length = if (size == 0L) 0L else end - start + 1L
                val responseHeaders = linkedMapOf(
                    "Accept-Ranges" to "bytes",
                    "Content-Length" to length.toString(),
                    "Content-Type" to mimeType(safeFilename),
                    "Connection" to "close"
                )
                if (selected != null) responseHeaders["Content-Range"] = "bytes $start-$end/$size"
                writeHeaders(output, if (selected == null) 200 else 206, if (selected == null) "OK" else "Partial Content", responseHeaders)
                output.flush()
                if (method == "HEAD" || length == 0L) return
                streamRange(output, start, end)
                output.flush()
                lastActivity.set(System.currentTimeMillis())
            }
        } catch (_: SocketException) {
            // Players commonly close a socket while seeking; this is expected.
        } catch (_: Exception) {
            // A broken player connection must not stop the listener or leak its socket.
        } finally {
            val remaining = activeConnections.decrementAndGet().coerceAtLeast(0)
            onConnectionCountChanged(remaining)
            lastActivity.set(System.currentTimeMillis())
        }
    }

    private fun streamRange(output: BufferedOutputStream, start: Long, end: Long) {
        val alignedStart = start - start % AES_BLOCK_SIZE
        var discardRemaining = (start - alignedStart).toInt()
        val wanted = end - start + 1L
        val encryptedLength = discardRemaining.toLong() + wanted
        val cipher = MegaCrypto.ctr(key, alignedStart)
        openEncryptedRange(alignedStart, alignedStart + encryptedLength - 1L).use { upstream ->
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            var encryptedRead = 0L
            var written = 0L
            while (encryptedRead < encryptedLength && written < wanted) {
                val count = upstream.read(buffer, 0, minOf(buffer.size.toLong(), encryptedLength - encryptedRead).toInt())
                if (count < 0) throw java.io.EOFException("MEGA stream ended before requested range")
                if (count == 0) continue
                encryptedRead += count
                val plain = cipher.update(buffer, 0, count) ?: ByteArray(0)
                val skipped = minOf(discardRemaining, plain.size)
                discardRemaining -= skipped
                val allowed = minOf(plain.size - skipped, (wanted - written).toInt())
                if (allowed > 0) {
                    output.write(plain, skipped, allowed)
                    written += allowed
                }
            }
            val tail = cipher.doFinal()
            if (written < wanted && tail.isNotEmpty()) {
                val skipped = minOf(discardRemaining, tail.size)
                discardRemaining -= skipped
                val allowed = minOf(tail.size - skipped, (wanted - written).toInt())
                if (allowed > 0) { output.write(tail, skipped, allowed); written += allowed }
            }
            if (written != wanted) throw java.io.EOFException("Decrypted stream ended before requested range")
        }
    }

    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { server?.close() }
        workers.shutdownNow()
        runCatching { onStopped() }
    }

    private sealed interface RangeResult {
        data class Valid(val start: Long, val end: Long) : RangeResult
        data object Invalid : RangeResult
    }

    private fun parseRange(value: String?, total: Long): RangeResult? {
        if (value == null) return null
        if (total <= 0L || !value.startsWith("bytes=")) return RangeResult.Invalid
        val spec = value.removePrefix("bytes=").trim()
        if (',' in spec) return RangeResult.Invalid
        val match = Regex("^(\\d+)-(\\d*)$").matchEntire(spec) ?: return RangeResult.Invalid
        val start = match.groupValues[1].toLongOrNull() ?: return RangeResult.Invalid
        val rawEnd = match.groupValues[2].takeIf { it.isNotEmpty() }?.toLongOrNull() ?: (total - 1L)
        if (start >= total || rawEnd < start) return RangeResult.Invalid
        return RangeResult.Valid(start, minOf(rawEnd, total - 1L))
    }

    private fun readLine(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (bytes.size() < MAX_HEADER_LINE) {
            val value = input.read()
            if (value < 0) return if (bytes.size() == 0) null else bytes.toString(StandardCharsets.ISO_8859_1.name())
            if (value == '\n'.code) break
            if (value != '\r'.code) bytes.write(value)
        }
        if (bytes.size() >= MAX_HEADER_LINE) throw java.io.IOException("HTTP header line too long")
        return bytes.toString(StandardCharsets.ISO_8859_1.name())
    }

    private fun respond(output: BufferedOutputStream, status: Int, text: String, headers: Map<String, String>) {
        writeHeaders(output, status, text, headers + ("Content-Length" to "0") + ("Connection" to "close"))
        output.flush()
    }

    private fun writeHeaders(output: BufferedOutputStream, status: Int, text: String, headers: Map<String, String>) {
        output.write("HTTP/1.1 $status $text\r\n".toByteArray(StandardCharsets.US_ASCII))
        headers.forEach { (name, value) -> output.write("$name: $value\r\n".toByteArray(StandardCharsets.US_ASCII)) }
        output.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
    }

    companion object {
        private const val AES_BLOCK_SIZE = 16L
        private const val STREAM_BUFFER_SIZE = 64 * 1024
        private const val MAX_HEADER_LINE = 16 * 1024
        const val DEFAULT_IDLE_STOP_MS = 5 * 60_000L

        fun sanitizeFilename(value: String): String = value
            .replace(Regex("[\\r\\n\\u0000-\\u001f\\\\/\"]"), "_")
            .trim().take(180).ifBlank { "media" }

        fun isStreamable(filename: String): Boolean = filename.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf(
            "mp4", "m4v", "mkv", "webm", "mov", "avi", "mp3", "flac", "m4a", "ogg", "oga", "opus", "wav", "aac"
        )

        fun mimeType(filename: String): String = when (filename.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            "aac" -> "audio/aac"
            else -> "application/octet-stream"
        }

        private fun constantTimeEquals(a: String, b: String): Boolean = MessageDigest.isEqual(
            a.toByteArray(StandardCharsets.UTF_8), b.toByteArray(StandardCharsets.UTF_8)
        )
    }
}
