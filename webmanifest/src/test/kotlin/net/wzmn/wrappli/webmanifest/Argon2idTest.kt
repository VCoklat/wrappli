package net.wzmn.wrappli.webmanifest

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Against the reference implementation (argon2-cffi). */
class Argon2idTest {
    private fun hash(password: String, passes: Int, kb: Int, goOn: () -> Boolean = { true }): String? {
        val per = 32
        val n = Argon2id.blocks(kb * 1024L)
        val room = Argon2id.Pieces(List((n + per - 1) / per) { ByteBuffer.allocateDirect(per * 1024).order(ByteOrder.nativeOrder()).asLongBuffer() }, per)
        val p = ByteArray(password.length / 2) { password.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return Argon2id.hash(p, ByteArray(16) { it.toByte() }, passes, kb * 1024L, 32, room, goOn)?.joinToString("") { "%02x".format(it) }
    }

    @Test fun `the least`() = assertEquals("194f3fdcce6156021f4a1228b92d04b4fc6bc14a69e51e2a459a18e190b570c6", hash("6b6174612073616e6469", 1, 64))
    @Test fun `more passes`() = assertEquals("209300722df15033991688c1f7034a7433afc4c4a00d6dcc4831c4281e314e78", hash("636f727265637420686f72736520c3a9", 3, 8192))
    @Test fun `no password, and memory that does not divide`() = assertEquals("84899c0b7f1b3e28fa20a770d8a46e79ed07873f641b54cda7059d2a74cd3075", hash("", 2, 1032))
    @Test fun `a long password, 64 MB`() = assertEquals("78064a88f6020ba34036d82e310b166025c42ce590be4b3eed1721f7e7811041", hash("7878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878", 4, 65536))
    @Test fun `it can be ended`() = assertNull(hash("00", 1, 64) { false })
}
