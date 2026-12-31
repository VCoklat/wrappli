package net.wzmn.wrappli.apkengine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** The one key that signs every generated app. Losing it means the apps can no longer be updated. */
class SigningKey(val privateKey: PrivateKey, val certificate: X509Certificate) {

    /** SHA-256 of the DER certificate, as lowercase hex. This is what Android compares on update. */
    val certificateSha256: String
        get() = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            .joinToString("") { "%02x".format(it) }

    fun toPkcs12(password: CharArray): ByteArray {
        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry(ALIAS, privateKey, password, arrayOf(certificate))
        return ByteArrayOutputStream().also { ks.store(it, password) }.toByteArray()
    }

    companion object {
        private const val ALIAS = "wrappli"

        fun generate(commonName: String = "Wrappli on-device key"): SigningKey {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            val pair = kpg.generateKeyPair()
            val now = System.currentTimeMillis()
            val notBefore = Date(now - TimeUnit.DAYS.toMillis(1))
            val notAfter = Date(now + TimeUnit.DAYS.toMillis(365L * 100))
            val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)
            // The certificate, written out here: a library for just these lines weighed more than the rest of the engine.
            val name = der(0x30, der(0x31, der(0x30, der(0x06, byteArrayOf(0x55, 4, 3)) + der(0x0c, commonName.toByteArray()))))
            // ecdsa-with-SHA256, 1.2.840.10045.4.3.2
            val algorithm = der(0x30, der(0x06, byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 4, 3, 2)))
            val body = der(
                0x30,
                der(0xa0, der(0x02, byteArrayOf(2))) + der(0x02, serial.toByteArray()) + algorithm + name +
                    der(0x30, time(notBefore) + time(notAfter)) + name + pair.public.encoded,
            )
            val signature = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(body); sign() }
            val whole = der(0x30, body + algorithm + der(0x03, byteArrayOf(0) + signature))
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(whole)) as X509Certificate
            cert.verify(pair.public)
            return SigningKey(pair.private, cert)
        }

        /** One element of DER: its kind, its length, what is in it. */
        private fun der(tag: Int, value: ByteArray): ByteArray {
            val n = value.size
            val length = when {
                n < 0x80 -> byteArrayOf(n.toByte())
                n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
                else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
            }
            return byteArrayOf(tag.toByte()) + length + value
        }

        /** Years before 2050 are written with two digits, later ones with four (RFC 5280). */
        private fun time(t: Date): ByteArray {
            fun f(pattern: String) = SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(t)
            return if (f("yyyy").toInt() < 2050) der(0x17, f("yyMMddHHmmss'Z'").toByteArray()) else der(0x18, f("yyyyMMddHHmmss'Z'").toByteArray())
        }

        fun fromPkcs12(bytes: ByteArray, password: CharArray): SigningKey {
            val ks = KeyStore.getInstance("PKCS12")
            ks.load(ByteArrayInputStream(bytes), password)
            val alias = ks.aliases().toList().first { ks.isKeyEntry(it) }
            val key = ks.getKey(alias, password) as PrivateKey
            val cert = ks.getCertificate(alias) as X509Certificate
            return SigningKey(key, cert)
        }
    }
}
