package com.punchmega.core.mega

import java.nio.ByteBuffer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

object MegaCrypto {
    data class FileKey(val aesKey: ByteArray, val nonce: ByteArray)
    fun decode(s: String): ByteArray {
        val normalized = s.replace('-', '+').replace('_', '/')
        return Base64.getDecoder().decode(normalized + "=".repeat((4 - normalized.length % 4) % 4))
    }
    fun unpack(key: ByteArray): FileKey {
        require(key.size == 32)
        return FileKey(ByteArray(16) { (key[it].toInt() xor key[it + 16].toInt()).toByte() }, key.copyOfRange(16, 24))
    }
    fun decryptNodeKey(encrypted: ByteArray, shared: ByteArray): ByteArray {
        require(shared.size == 16 && encrypted.size in listOf(16, 32))
        return Cipher.getInstance("AES/ECB/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(shared, "AES")); doFinal(encrypted) }
    }
    fun attributeName(encoded: String, key: ByteArray): String {
        val plain = Cipher.getInstance("AES/CBC/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
            doFinal(decode(encoded))
        }.toString(Charsets.UTF_8).trimEnd('\u0000')
        require(plain.startsWith("MEGA{")) { "Invalid attribute key or data" }
        return Json.parseToJsonElement(plain.removePrefix("MEGA")).jsonObject["n"]?.jsonPrimitive?.content ?: ""
    }
    fun ctr(key: FileKey, alignedOffset: Long): Cipher {
        require(alignedOffset >= 0 && alignedOffset % 16 == 0L && key.nonce.size == 8)
        val iv = ByteBuffer.allocate(16).put(key.nonce).putLong(alignedOffset / 16).array()
        return Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key.aesKey, "AES"), IvParameterSpec(iv)) }
    }
}
