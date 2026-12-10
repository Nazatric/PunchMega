package com.punchmega.core.mega

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MegaMacVerifierTest {
    private val aesKey = ByteArray(16) { it.toByte() }
    private val nonce = ByteArray(8) { (it + 16).toByte() }

    @Test fun emptyFileHasZeroMetaMac() {
        assertArrayEquals(ByteArray(8), MegaMacVerifier.calculate(byteArrayOf(), keyed(ByteArray(8))))
    }

    @Test fun matchesIndependentSmallFileReferenceVector() {
        val plain = "PunchMega MAC reference vector".toByteArray(Charsets.UTF_8)
        val expected = hex("ccb4c4ea257ed406")
        assertArrayEquals(expected, MegaMacVerifier.calculate(plain, keyed(expected)))
        assertTrue(MegaMacVerifier(keyed(expected)).apply { update(plain, 0, 7); update(plain, 7, plain.size - 7) }.verify())
    }

    @Test fun matchesReferenceVectorAcrossIncreasingChunkSchedule() {
        val plain = ByteArray(4 * 1024 * 1024 + 777) { ((it * 31 + 7) and 0xff).toByte() }
        val expected = hex("31831ef77aec72cb")
        assertArrayEquals(expected, MegaMacVerifier.calculate(plain, keyed(expected)))
    }

    @Test fun everyInputBitFlipIsDetected() {
        val plain = "PunchMega MAC reference vector".toByteArray(Charsets.UTF_8)
        val expected = hex("ccb4c4ea257ed406")
        for (index in plain.indices) {
            val changed = plain.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertFalse("bit flip at byte $index", MegaMacVerifier(keyed(expected)).apply { update(changed) }.verify())
        }
    }

    @Test fun partialUpdatesDoNotChangeChunkBoundaries() {
        val plain = ByteArray(131_073) { (it * 17).toByte() }
        val expected = hex("e890a0dc2969eb1e")
        val verifier = MegaMacVerifier(keyed(expected))
        var offset = 0
        while (offset < plain.size) {
            val count = minOf((offset % 997) + 1, plain.size - offset)
            verifier.update(plain, offset, count)
            offset += count
        }
        assertTrue(verifier.verify())
    }

    /** Construct a packed MEGA key for the chosen AES/nonce and reference meta-MAC. */
    private fun keyed(meta: ByteArray): ByteArray {
        require(meta.size == 8)
        val secondHalf = nonce + meta
        val firstHalf = ByteArray(16) { (aesKey[it].toInt() xor secondHalf[it].toInt()).toByte() }
        return firstHalf + secondHalf
    }

    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
