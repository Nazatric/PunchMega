package com.punchmega.core.mega
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test
class MegaCryptoTest {
    @Test fun base64() { assertArrayEquals(byteArrayOf(-1, -2), MegaCrypto.decode("__4")) }
    @Test fun unpack() {
        val k = ByteArray(32) { it.toByte() }; val f = MegaCrypto.unpack(k)
        assertArrayEquals(ByteArray(16) { (k[it].toInt() xor k[it+16].toInt()).toByte() }, f.aesKey)
        assertArrayEquals(k.copyOfRange(16,24), f.nonce)
    }
    @Test fun nodeKeyEcb() {
        val shared = ByteArray(16) { (it * 2).toByte() }
        val key = ByteArray(32) { (it + 3).toByte() }
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(shared, "AES"))
        assertArrayEquals(key, MegaCrypto.decryptNodeKey(cipher.doFinal(key), shared))
    }
    @Test fun attributes() {
        val key = ByteArray(16) { it.toByte() }; val text = "MEGA{\"n\":\"hello.txt\"}".toByteArray()
        val data = text.copyOf((text.size + 15) / 16 * 16)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key,"AES"), IvParameterSpec(ByteArray(16)))
        assertEquals("hello.txt", MegaCrypto.attributeName(Base64.getUrlEncoder().withoutPadding().encodeToString(cipher.doFinal(data)), key))
    }
    @Test fun resume() {
        val key = MegaCrypto.unpack(ByteArray(32) { it.toByte() }); val plain = ByteArray(257) { (it * 7).toByte() }
        val encrypted = MegaCrypto.ctr(key, 0).doFinal(plain); val k = 73; val aligned = k - k % 16
        val resumed = MegaCrypto.ctr(key, aligned.toLong()).doFinal(encrypted.copyOfRange(aligned, encrypted.size))
        val full = MegaCrypto.ctr(key, 0).doFinal(encrypted)
        val firstPass = MegaCrypto.ctr(key, 0).doFinal(encrypted.copyOfRange(0, k))
        assertArrayEquals(plain, full)
        assertArrayEquals(full, firstPass.copyOfRange(0, aligned) + resumed)
    }
}
