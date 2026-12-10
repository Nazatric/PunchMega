package com.punchmega.core.mega

import java.io.InputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Incremental verifier for MEGA's chunked AES-CBC MAC of decrypted file bytes. */
class MegaMacVerifier(unpackedFileKey: ByteArray) {
    private val aesKey: ByteArray
    private val nonce: ByteArray
    private val expectedMetaMac: ByteArray
    private val cipher: Cipher
    private val fileMac = ByteArray(BLOCK_SIZE)
    private var chunkMac: ByteArray
    private var nextChunkSize = INITIAL_CHUNK_SIZE
    private var bytesInChunk = 0
    private var bytesSeen = 0L
    private val partial = ByteArray(BLOCK_SIZE)
    private var partialCount = 0
    private var finished: ByteArray? = null

    init {
        require(unpackedFileKey.size == FILE_KEY_SIZE) { "MEGA file key must be 32 bytes" }
        aesKey = ByteArray(16) { (unpackedFileKey[it].toInt() xor unpackedFileKey[it + 16].toInt()).toByte() }
        nonce = unpackedFileKey.copyOfRange(16, 24)
        expectedMetaMac = unpackedFileKey.copyOfRange(24, 32)
        cipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"))
        }
        chunkMac = ByteArray(BLOCK_SIZE).also { mac ->
            nonce.copyInto(mac, 0)
            nonce.copyInto(mac, nonce.size)
        }
    }

    fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        check(finished == null) { "MAC verifier already finalized" }
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
        var cursor = offset
        var remaining = length
        while (remaining > 0) {
            val untilChunkEnd = nextChunkSize - bytesInChunk
            val count = minOf(remaining, untilChunkEnd, BLOCK_SIZE - partialCount)
            bytes.copyInto(partial, partialCount, cursor, cursor + count)
            partialCount += count
            bytesInChunk += count
            bytesSeen += count
            cursor += count
            remaining -= count
            if (partialCount == BLOCK_SIZE) processBlock(partial)
            if (bytesInChunk == nextChunkSize) completeChunk()
        }
    }

    fun update(value: Int) = update(byteArrayOf(value.toByte()))

    /** Returns the 8-byte condensed meta-MAC; zero-length files use eight zero bytes. */
    fun finish(): ByteArray {
        finished?.let { return it.copyOf() }
        if (bytesSeen == 0L) {
            finished = ByteArray(8)
            return finished!!.copyOf()
        }
        if (partialCount > 0 || bytesInChunk > 0) {
            if (partialCount > 0) {
                partial.fill(0, partialCount, BLOCK_SIZE)
                processBlock(partial)
            }
            foldChunk()
        }
        val result = ByteArray(8)
        for (group in 0..1) {
            val left = readInt(fileMac, group * 8)
            val right = readInt(fileMac, group * 8 + 4)
            writeInt(result, group * 4, left xor right)
        }
        finished = result
        return result.copyOf()
    }

    fun verify(): Boolean = MessageDigest.isEqual(finish(), expectedMetaMac)
    fun expected(): ByteArray = expectedMetaMac.copyOf()
    fun bytesProcessed(): Long = bytesSeen

    private fun processBlock(block: ByteArray) {
        for (i in 0 until BLOCK_SIZE) chunkMac[i] = (chunkMac[i].toInt() xor block[i].toInt()).toByte()
        chunkMac = cipher.doFinal(chunkMac)
        partial.fill(0)
        partialCount = 0
    }

    private fun completeChunk() {
        foldChunk()
        nextChunkSize = minOf(nextChunkSize + CHUNK_STEP, MAX_CHUNK_SIZE)
        bytesInChunk = 0
        chunkMac = newChunkMac()
    }

    private fun foldChunk() {
        for (i in 0 until BLOCK_SIZE) fileMac[i] = (fileMac[i].toInt() xor chunkMac[i].toInt()).toByte()
        val folded = cipher.doFinal(fileMac)
        folded.copyInto(fileMac)
    }

    private fun newChunkMac() = ByteArray(BLOCK_SIZE).also { mac ->
        nonce.copyInto(mac, 0)
        nonce.copyInto(mac, nonce.size)
    }

    companion object {
        private const val FILE_KEY_SIZE = 32
        private const val BLOCK_SIZE = 16
        private const val INITIAL_CHUNK_SIZE = 128 * 1024
        private const val CHUNK_STEP = 128 * 1024
        private const val MAX_CHUNK_SIZE = 1024 * 1024

        fun calculate(plaintext: ByteArray, unpackedFileKey: ByteArray): ByteArray =
            MegaMacVerifier(unpackedFileKey).apply { update(plaintext) }.finish()

        fun calculate(input: InputStream, size: Long, unpackedFileKey: ByteArray): ByteArray {
            require(size >= 0)
            val verifier = MegaMacVerifier(unpackedFileKey)
            val buffer = ByteArray(256 * 1024)
            var remaining = size
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count < 0) throw java.io.EOFException("Expected $size bytes; received ${size - remaining}")
                if (count == 0) continue
                verifier.update(buffer, 0, count)
                remaining -= count
            }
            return verifier.finish()
        }

        private fun readInt(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() shl 24) or
                ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                (bytes[offset + 3].toInt() and 0xff)

        private fun writeInt(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 24).toByte()
            bytes[offset + 1] = (value ushr 16).toByte()
            bytes[offset + 2] = (value ushr 8).toByte()
            bytes[offset + 3] = value.toByte()
        }
    }
}
