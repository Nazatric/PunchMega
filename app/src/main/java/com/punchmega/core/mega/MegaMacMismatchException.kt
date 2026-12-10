package com.punchmega.core.mega

import java.io.IOException

class MegaMacMismatchException(expected: ByteArray, computed: ByteArray) : IOException("MEGA file MAC mismatch") {
    val expectedHex: String = expected.joinToString("") { "%02x".format(it) }
    val computedHex: String = computed.joinToString("") { "%02x".format(it) }
}
