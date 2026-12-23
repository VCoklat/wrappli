package net.wzmn.wrappli.webmanifest

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class PasskeyFileTest {
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val id = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 7 })
    private fun entry(rpId: String = "example.com", key: ByteArray = pair.private.encoded, userId: String = "YWJj") = PasskeyFile.Entry(id, rpId, userId, "דנה \"x\"", 5, key)
    private val password = "correct horse".toCharArray()

    @Test fun comesBackAndStillSigns() {
        val file = PasskeyFile.write(listOf(entry()), password, 1000)
        val e = PasskeyFile.read(file, password).single()
        assertEquals(listOf(id, "example.com", "YWJj", "דנה \"x\"", 5L), listOf(e.id, e.rpId, e.userId, e.userName, e.created))
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(PasskeyFile.privateKey(e.key)); update(id.toByteArray()); sign() }
        assertTrue(Signature.getInstance("SHA256withECDSA").run { initVerify(pair.public); update(id.toByteArray()); verify(sig) })
        assertFalse("nothing readable in the file", String(file, Charsets.ISO_8859_1).contains("example.com"))
    }

    @Test fun wrongPasswordAndDamage() {
        val file = PasskeyFile.write(listOf(entry()), password, 1000)
        assertThrows(PasskeyFile.WrongPassword::class.java) { PasskeyFile.read(file, "other".toCharArray()) }
        for (at in listOf(15, 40, file.size - 1)) assertThrows(PasskeyFile.WrongPassword::class.java) { PasskeyFile.read(file.copyOf().also { it[at] = (it[at] + 1).toByte() }, password) }
        for (bad in listOf(ByteArray(0), "hello".toByteArray(), ByteArray(500), file.copyOf(40))) assertThrows(PasskeyFile.NotPasskeys::class.java) { PasskeyFile.read(bad, password) }
    }

    @Test fun badEntriesAreRefused() {
        for (e in listOf(entry(rpId = "localhost"), entry(rpId = "a.com/x"), entry(key = ByteArray(40)), entry(userId = "")))
            assertThrows(PasskeyFile.NotPasskeys::class.java) { PasskeyFile.read(PasskeyFile.write(listOf(e), password, 1000), password) }
    }

    @Test fun oneKeyCannotStandInForAnother() {
        val k = ByteArray(32) { 1 }
        val sealed = PasskeyFile.seal(k, pair.private.encoded, "a|example.com".toByteArray())
        assertArrayEquals(pair.private.encoded, PasskeyFile.open(k, sealed, "a|example.com".toByteArray()))
        assertThrows(javax.crypto.AEADBadTagException::class.java) { PasskeyFile.open(k, sealed, "a|evil.com".toByteArray()) }
    }

    @Test fun keePassForm() {
        val m = Json.parseObject(String(PasskeyFile.forKeePass(entry())))
        assertEquals(setOf("relyingParty", "url", "username", "credentialId", "userHandle", "privateKey"), m.keys)
        val pem = m["privateKey"] as String
        assertTrue(pem.startsWith("-----BEGIN PRIVATE KEY-----\n") && pem.trim().endsWith("-----END PRIVATE KEY-----"))
        assertArrayEquals(pair.private.encoded, Base64.getMimeDecoder().decode(pem.lines().filter { !it.startsWith("-") }.joinToString("")))
    }
}
