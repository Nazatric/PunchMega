package com.punchmega.core.mega

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.*
import org.junit.Test

class MegaFolderTreeTest {
    private val input = "https://mega.nz/folder/401H0aoT#2h1JiBk4ttG 68dF2c6KNtA"
    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun attrs(name: String, key: ByteArray): String {
        val data = "MEGA{\"n\":\"$name\"}".toByteArray(); val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
        return encode(cipher.doFinal(data.copyOf((data.size + 15) / 16 * 16)))
    }
    @Test fun externalRootAndMultipleKeys() {
        val link = MegaUrlParser.parse(input)!!; val shared = MegaCrypto.decode(link.key)
        val nodeKey = ByteArray(16) { it.toByte() }
        val cipher = Cipher.getInstance("AES/ECB/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(shared, "AES"))
        val valid = encode(cipher.doFinal(nodeKey)); val attr = attrs("Root", nodeKey)
        val json = Json.parseToJsonElement("""[{"h":"401H0aoT","p":"outside","t":1,"a":"$attr","k":"wrong:AAAA/owner:$valid"},{"h":"broken","p":"401H0aoT","t":0,"s":1,"a":"bad","k":"x:bad"},{"h":"broken","p":"401H0aoT","t":0,"s":1,"a":"bad","k":"x:bad"}]""").jsonArray
        val messages = mutableListOf<String>()
        val tree = MegaTreeResolver.decodeFolder(link, json) { messages.add(it) }
        assertEquals("401H0aoT", tree.rootId); assertEquals("Root", tree.nodes.first().name)
        assertEquals("Unreadable item", tree.nodes.last().name); assertEquals(2, tree.nodes.size)
        assertTrue(messages.any { it.contains("broken") }); assertTrue(messages.any { it.contains("duplicate") })
    }
    @Test fun apiErrorArray() {
        try { MegaApi.parseResponse(Json.parseToJsonElement("[-9]")); fail("Expected error") }
        catch (e: MegaApiException) { assertTrue(e.message!!.contains("unavailable")) }
    }
}
