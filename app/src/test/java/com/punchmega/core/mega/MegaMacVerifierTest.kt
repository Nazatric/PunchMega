package com.punchmega.core.mega

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MegaMacVerifierTest {
    private val keyPrefix = ByteArray(24) { it.toByte() }

    @Test fun emptyFileHasZeroMetaMac() {
        assertArrayEquals(ByteArray(8), MegaMacVerifier.calculate(byteArrayOf(), keyed(ByteArray(8))))
    }

    @Test fun matchesIndependentSmallFileReferenceVector() {
        val plain = "PunchMega MAC reference vector".toByteArray(Charsets.UTF_8)
        val expected = hex("95fca727bf1018b3")
        assertArrayEquals(expected, MegaMacVerifier.calculate(plain, keyed(expected)))
        assertTrue(MegaMacVerifier(keyed(expected)).apply { update(plain, 0, 7); update(plain, 7, plain.size - 7) }.verify())
    }

    @Test fun matchesReferenceVectorAcrossIncreasingChunkSchedule() {
        val plain = ByteArray(4 * 1024 * 1024 + 777) { ((it * 31 + 7) and 0xff).toByte() }
        val expected = hex("50b4224e45567504")
        assertArrayEquals(expected, MegaMacVerifier.calculate(plain, keyed(expected)))
    }

    @Test fun everyInputBitFlipIsDetected() {
        val plain = "PunchMega MAC reference vector".toByteArray(Charsets.UTF_8)
        val expected = hex("95fca727bf1018b3")
        for (index in plain.indices) {
            val changed = plain.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertFalse("bit flip at byte $index", MegaMacVerifier(keyed(expected)).apply { update(changed) }.verify())
        }
    }

    @Test fun partialUpdatesDoNotChangeChunkBoundaries() {
        val plain = ByteArray(131_073) { (it * 17).toByte() }
        val expected = hex("e8312355c18021d1")
        val verifier = MegaMacVerifier(keyed(expected))
        var offset = 0
        while (offset < plain.size) {
            val count = minOf((offset % 997) + 1, plain.size - offset)
            verifier.update(plain, offset, count)
            offset += count
        }
        assertTrue(verifier.verify())
    }

    private fun keyed(meta: ByteArray): ByteArray = keyPrefix + meta
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
