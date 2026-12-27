package net.wzmn.wrappli.manager

import android.annotation.TargetApi
import android.content.Context
import android.os.Build
import android.security.KeyPairGeneratorSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import net.wzmn.wrappli.apkengine.SigningKey
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.PublicKey
import java.security.SecureRandom
import java.util.Calendar
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.security.auth.x500.X500Principal

/**
 * Holds the one signing key for all generated apps.
 *
 * The key itself must be exportable (backups), so it cannot live in Android Keystore. It is kept
 * in `signing.key`, encrypted with AES-256-GCM under a Keystore key (StrongBox when the phone has
 * one) that never leaves this phone: the file alone, copied off the phone, is useless.
 *
 * Backups: Wrappli's own backup file takes the key from here and protects it with the user's
 * password ([BackupFile]). Android's backup cannot use the encrypted file (the Keystore key does not
 * travel), so [ManagerBackupAgent] hands it a copy under [BACKUP_FILE] for the moment of the backup,
 * only into end-to-end encrypted backups, and turns it back into `signing.key` after a restore.
 */
object KeyRepository {
    private const val FILE = "signing.key"
    /** The prototype's file, a PKCS#12 with a fixed password; moved to [FILE] on first use. */
    private const val OLD_FILE = "signing.p12"
    /** Plain form for Android's own backup only; see [ManagerBackupAgent]. */
    const val BACKUP_FILE = "signing-backup.p12"
    /** Last-resort wrap key file on API 22 devices whose RSA Keystore is unavailable. */
    private const val LEGACY_WRAP_FILE = "signing.wrap"
    /** PKCS#12 needs a password; the protection is the encryption around it (or the backup's). */
    private val INNER_PASSWORD = "wrappli".toCharArray()
    private val OLD_PASSWORD = "wrappli-prototype".toCharArray()

    private const val KEYSTORE = "AndroidKeyStore"
    private const val WRAP_ALIAS = "wrappli-signing-key-wrap"
    private const val LEGACY_RSA_ALIAS = "wrappli-signing-key-rsa"
    private val MAGIC = "WRK1".toByteArray()
    private val MAGIC_RSA = "WRK2".toByteArray()
    private val MAGIC_FILE = "WRK3".toByteArray()
    private const val IV_LENGTH = 12

    @Volatile private var cached: SigningKey? = null

    /** The key if one was created already; never creates one. */
    @Synchronized
    fun existing(context: Context): SigningKey? {
        cached?.let { return it }
        return load(context)?.also { cached = it }
    }

    /** Puts a key from a backup in place of the current one (the caller checked it is safe). */
    @Synchronized
    fun replace(context: Context, key: SigningKey) {
        save(context, key)
        cached = key
    }

    @Synchronized
    fun getOrCreate(context: Context): SigningKey {
        cached?.let { return it }
        val key = load(context) ?: SigningKey.generate().also { save(context, it) }
        cached = key
        return key
    }

    /** Writes the plain copy for Android's backup; [deleteBackupCopy] removes it afterwards. */
    @Synchronized
    fun writeBackupCopy(context: Context) {
        val key = existing(context) ?: return
        writeAtomically(context, File(context.filesDir, BACKUP_FILE), key.toPkcs12(INNER_PASSWORD))
    }

    fun deleteBackupCopy(context: Context) {
        File(context.filesDir, BACKUP_FILE).delete()
    }

    /**
     * Reads the key; moves an older form (the prototype's file, or a copy just restored by
     * Android's backup) into the encrypted file first. Never makes a new key: when `signing.key`
     * exists but cannot be opened (its Keystore key is gone) this throws, so the apps' key is not
     * silently replaced by one that cannot update them.
     */
    private fun load(context: Context): SigningKey? {
        val dir = context.filesDir
        val file = File(dir, FILE)
        // Android's restore leaves the plain copy; it wins over whatever was here.
        for ((name, password) in listOf(BACKUP_FILE to INNER_PASSWORD, OLD_FILE to OLD_PASSWORD)) {
            val plain = File(dir, name)
            if (!plain.exists()) continue
            if (name == OLD_FILE && file.exists()) { plain.delete(); continue }
            val key = SigningKey.fromPkcs12(plain.readBytes(), password)
            save(context, key)
            plain.delete()
            return key
        }
        if (!file.exists()) return null
        return SigningKey.fromPkcs12(decrypt(context, file.readBytes()), INNER_PASSWORD)
    }

    private fun save(context: Context, key: SigningKey) {
        writeAtomically(context, File(context.filesDir, FILE), encrypt(context, key.toPkcs12(INNER_PASSWORD)))
    }

    private fun writeAtomically(context: Context, file: File, bytes: ByteArray) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(bytes)
        check(tmp.renameTo(file)) { context.getString(R.string.core_key_save_failed, file.name) }
    }

    private fun encrypt(context: Context, plain: ByteArray): ByteArray {
        if (Build.VERSION.SDK_INT >= 23) return encryptApi23(plain)
        return runCatching { encryptLegacyRsa(context, plain) }.getOrElse { e ->
            android.util.Log.w("Wrappli", "API 22 Keystore RSA unavailable, falling back to private wrap key", e)
            encryptLegacyFile(context, plain)
        }
    }

    @TargetApi(23)
    private fun encryptApi23(plain: ByteArray): ByteArray {
        fun start() = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey(create = true)) }
        // Some phones make the Keystore key in their separate security chip and then refuse to use it
        // ("Keystore operation failed"). The file is written anew here anyway, so a new Keystore key,
        // in the phone's ordinary secure hardware, loses nothing.
        val cipher = try { start() } catch (e: GeneralSecurityException) {
            android.util.Log.w("Wrappli", "Keystore key refused, making another", e)
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(WRAP_ALIAS)
            generate(strongBox = false)
            start()
        }
        val iv = cipher.iv
        check(iv.size == IV_LENGTH)
        return MAGIC + iv + cipher.doFinal(plain)
    }

    private fun decrypt(context: Context, bytes: ByteArray): ByteArray {
        check(bytes.size > MAGIC.size + IV_LENGTH) { context.getString(R.string.core_key_damaged) }
        val head = bytes.copyOf(MAGIC.size)
        return when {
            head.contentEquals(MAGIC) -> {
                check(Build.VERSION.SDK_INT >= 23) { context.getString(R.string.core_key_wrap_missing) }
                decryptApi23(context, bytes)
            }
            head.contentEquals(MAGIC_RSA) -> decryptLegacyRsa(context, bytes)
            head.contentEquals(MAGIC_FILE) -> decryptLegacyFile(context, bytes)
            else -> error(context.getString(R.string.core_key_damaged))
        }
    }

    @TargetApi(23)
    private fun decryptApi23(context: Context, bytes: ByteArray): ByteArray {
        val wrap = wrapKey(create = false)
            ?: error(context.getString(R.string.core_key_wrap_missing))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrap, GCMParameterSpec(128, bytes, MAGIC.size, IV_LENGTH))
        return cipher.doFinal(bytes, MAGIC.size + IV_LENGTH, bytes.size - MAGIC.size - IV_LENGTH)
    }

    /** Android 5.1 (API 22): AES key wrapped with AndroidKeyStore RSA-2048 (`WRK2`). */
    private fun encryptLegacyRsa(context: Context, plain: ByteArray): ByteArray {
        val pub = legacyRsaPublic(context)
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val wrapped = Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
            init(Cipher.ENCRYPT_MODE, pub)
            doFinal(raw)
        }
        val iv = ByteArray(IV_LENGTH).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(raw, "AES"), GCMParameterSpec(128, iv))
        }
        val ct = cipher.doFinal(plain)
        return ByteBuffer.allocate(MAGIC_RSA.size + 4 + wrapped.size + IV_LENGTH + ct.size)
            .put(MAGIC_RSA).putInt(wrapped.size).put(wrapped).put(iv).put(ct).array()
    }

    private fun decryptLegacyRsa(context: Context, bytes: ByteArray): ByteArray {
        val buf = ByteBuffer.wrap(bytes, MAGIC_RSA.size, bytes.size - MAGIC_RSA.size)
        val wrappedLen = buf.int
        check(wrappedLen in 1..(buf.remaining() - IV_LENGTH - 1)) { context.getString(R.string.core_key_damaged) }
        val wrapped = ByteArray(wrappedLen).also { buf.get(it) }
        val iv = ByteArray(IV_LENGTH).also { buf.get(it) }
        val ct = ByteArray(buf.remaining()).also { buf.get(it) }
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val priv = (ks.getKey(LEGACY_RSA_ALIAS, null) as? PrivateKey)
            ?: error(context.getString(R.string.core_key_wrap_missing))
        val raw = Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
            init(Cipher.DECRYPT_MODE, priv)
            doFinal(wrapped)
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(raw, "AES"), GCMParameterSpec(128, iv))
        }
        return cipher.doFinal(ct)
    }

    @Suppress("DEPRECATION")
    private fun legacyRsaPublic(context: Context): PublicKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        ks.getCertificate(LEGACY_RSA_ALIAS)?.publicKey?.let { return it }
        val start = Calendar.getInstance()
        val end = Calendar.getInstance().apply { add(Calendar.YEAR, 30) }
        val spec = KeyPairGeneratorSpec.Builder(context.applicationContext)
            .setAlias(LEGACY_RSA_ALIAS)
            .setSubject(X500Principal("CN=Wrappli"))
            .setSerialNumber(BigInteger.ONE)
            .setStartDate(start.time)
            .setEndDate(end.time)
            .build()
        return KeyPairGenerator.getInstance("RSA", KEYSTORE).apply { initialize(spec) }.generateKeyPair().public
    }

    /** Fallback when Android 5.1 Keystore cannot generate RSA keys: app-private wrap key (`WRK3`). */
    private fun encryptLegacyFile(context: Context, plain: ByteArray): ByteArray {
        val f = File(context.filesDir, LEGACY_WRAP_FILE)
        val raw = if (f.exists() && f.length() == 32L) f.readBytes() else ByteArray(32).also {
            SecureRandom().nextBytes(it)
            writeAtomically(context, f, it)
        }
        val iv = ByteArray(IV_LENGTH).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(raw, "AES"), GCMParameterSpec(128, iv))
        }
        return MAGIC_FILE + iv + cipher.doFinal(plain)
    }

    private fun decryptLegacyFile(context: Context, bytes: ByteArray): ByteArray {
        val f = File(context.filesDir, LEGACY_WRAP_FILE)
        if (!f.exists() || f.length() != 32L) error(context.getString(R.string.core_key_wrap_missing))
        val raw = f.readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(raw, "AES"), GCMParameterSpec(128, bytes, MAGIC_FILE.size, IV_LENGTH))
        }
        return cipher.doFinal(bytes, MAGIC_FILE.size + IV_LENGTH, bytes.size - MAGIC_FILE.size - IV_LENGTH)
    }

    @TargetApi(23)
    private fun wrapKey(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return try {
            generate(strongBox = Build.VERSION.SDK_INT >= 28)
        } catch (_: ProviderException) {
            // No such chip (StrongBoxUnavailableException), or it failed.
            generate(strongBox = false)
        }
    }

    @TargetApi(23)
    private fun generate(strongBox: Boolean): SecretKey {
        val builder = KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
        if (Build.VERSION.SDK_INT >= 28) builder.setIsStrongBoxBacked(strongBox)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(builder.build()) }.generateKey()
    }
}
