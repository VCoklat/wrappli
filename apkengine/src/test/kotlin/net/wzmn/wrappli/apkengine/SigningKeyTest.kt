package net.wzmn.wrappli.apkengine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Date

class SigningKeyTest {
    @Test fun `the certificate is a proper one and survives being kept`() {
        val key = SigningKey.generate("Wrappli test key")
        val c = key.certificate
        c.checkValidity()
        c.checkValidity(Date(System.currentTimeMillis() + 99L * 365 * 24 * 3600 * 1000))
        c.verify(c.publicKey)
        assertEquals(3, c.version)
        assertEquals("CN=Wrappli test key", c.subjectX500Principal.name)
        assertEquals(c.subjectX500Principal, c.issuerX500Principal)
        assertEquals("SHA256withECDSA", c.sigAlgName)
        val pass = "x".toCharArray()
        assertArrayEquals(c.encoded, SigningKey.fromPkcs12(key.toPkcs12(pass), pass).certificate.encoded)
    }
}
