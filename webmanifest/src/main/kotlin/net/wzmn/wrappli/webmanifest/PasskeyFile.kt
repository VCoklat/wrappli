package net.wzmn.wrappli.webmanifest

import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * An app's passkeys out of the app: a file under a password (to restore from), and one passkey as
 * KeePassXC reads it. Also the encryption of each key where the app keeps it ([seal], [open]).
 */
object PasskeyFile {
    /** [id] and [userId]: base64url, as sites and browsers write them. [key]: the private key, PKCS#8. */
    class Entry(val id: String, val rpId: String, val userId: String, val userName: String, val created: Long, val key: ByteArray)

    class WrongPassword : Exception("wrong password or damaged file")
    class NotPasskeys(message: String) : Exception(message)

    private val MAGIC = "WRAPPLIPK1".toByteArray()
    private const val HEADER = 10 + 4 + 16
    const val ITERATIONS = 600_000
    const val MAX_SIZE = 4 * 1024 * 1024

    /** Magic, iterations (int), salt (16), then the list as JSON under AES-256-GCM; all before it is authenticated. */
    fun write(entries: List<Entry>, password: CharArray, iterations: Int = ITERATIONS): ByteArray {
        val e = Base64.getEncoder()
        val json = Json.write(mapOf("passkeys" to entries.map {
            mapOf("id" to it.id, "rpId" to it.rpId, "userId" to it.userId, "userName" to it.userName, "created" to it.created, "key" to e.encodeToString(it.key))
        }))
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val header = MAGIC + ByteBuffer.allocate(4).putInt(iterations).array() + salt
        return header + seal(derive(password, salt, iterations), json.toByteArray(), header)
    }

    fun read(bytes: ByteArray, password: CharArray): List<Entry> {
        if (!isPasskeys(bytes)) throw NotPasskeys("not a passkeys file")
        val iterations = ByteBuffer.wrap(bytes, MAGIC.size, 4).int
        if (iterations !in 1..5_000_000) throw NotPasskeys("iterations $iterations")
        val header = bytes.copyOf(HEADER)
        val json = try {
            open(derive(password, header.copyOfRange(14, HEADER), iterations), bytes.copyOfRange(HEADER, bytes.size), header)
        } catch (_: AEADBadTagException) { throw WrongPassword() }
        val list = Json.parseObject(String(json))["passkeys"] as? List<*> ?: throw NotPasskeys("no list")
        return list.mapNotNull { it as? Map<*, *> }.map { m ->
            fun text(k: String) = m[k] as? String ?: throw NotPasskeys("no $k")
            Entry(text("id"), text("rpId"), text("userId"), text("userName"), (m["created"] as? Number)?.toLong() ?: 0, Base64.getDecoder().decode(text("key"))).also(::check)
        }
    }

    fun isPasskeys(bytes: ByteArray) = bytes.size in HEADER + 28..MAX_SIZE && bytes.copyOf(MAGIC.size).contentEquals(MAGIC)

    private fun check(e: Entry) {
        val d = Base64.getUrlDecoder()
        if (runCatching { d.decode(e.id).size in 16..1023 && d.decode(e.userId).size in 1..64 }.getOrDefault(false).not()) throw NotPasskeys("a bad id")
        if (WebAuthn.rpId("https://${e.rpId}", e.rpId) != e.rpId) throw NotPasskeys("a bad site")
        if ((runCatching { privateKey(e.key) }.getOrNull() as? ECPrivateKey)?.params?.order?.bitLength() != 256) throw NotPasskeys("a bad key")
    }

    fun privateKey(pkcs8: ByteArray): PrivateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))

    /** One passkey, NOT protected, as KeePassXC's "Import passkey" reads it (its PasskeyExporter / PasskeyImporter). */
    fun forKeePass(e: Entry): ByteArray = Json.write(mapOf(
        "relyingParty" to e.rpId, "url" to "https://${e.rpId}", "username" to e.userName, "credentialId" to e.id, "userHandle" to e.userId,
        "privateKey" to "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(e.key) + "\n-----END PRIVATE KEY-----\n",
    )).toByteArray()

    /** IV (12), then AES-256-GCM of [data]; [bound] must be the same to open it. */
    fun seal(key: ByteArray, data: ByteArray, bound: ByteArray): ByteArray {
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        return iv + cipher(Cipher.ENCRYPT_MODE, key, iv, bound).doFinal(data)
    }

    fun open(key: ByteArray, sealed: ByteArray, bound: ByteArray): ByteArray =
        cipher(Cipher.DECRYPT_MODE, key, sealed.copyOf(12), bound).doFinal(sealed, 12, sealed.size - 12)

    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray, bound: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(bound)
    }

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
    }
}
