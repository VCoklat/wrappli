package net.wzmn.wrappli.manager

import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A new version of Wrappli over a line that breaks: what came stays, and only the rest is asked for. */
class DownloadGoesOnTest {
    @Test fun onlyTheRest() {
        val whole = ByteArray(300_000) { (it * 31 % 251).toByte() }
        val asked = mutableListOf<Int>()
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (true) server.accept().use { s ->
                val lines = generateSequence(s.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
                val from = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")?.trimEnd('-')?.trim()?.toInt() ?: 0
                asked += from
                val head = if (from > 0) "206 Partial Content" else "200 OK"
                s.getOutputStream().write("HTTP/1.1 $head\r\nContent-Length: ${whole.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
                // the first time it breaks at two thirds
                s.getOutputStream().write(whole, from, if (from == 0) 200_000 else whole.size - from)
                s.getOutputStream().flush()
            }
        }
        val dir = File.createTempFile("wrappli", "").apply { delete(); mkdirs() }
        val sha = MessageDigest.getInstance("SHA-256").digest(whole).joinToString("") { "%02x".format(it) }
        val to = File(dir, "a.apk")
        SelfUpdate.download(SelfUpdate.Release("1", "", "http://127.0.0.1:${server.localPort}/a", sha), to) {}
        assertArrayEquals(whole, to.readBytes())
        assertEquals(0, asked.first())
        assertTrue("asked from $asked", asked.size == 2 && asked[1] in 1..200_000)
        assertFalse(File(dir, "a.apk.part").exists())
        dir.deleteRecursively()
    }
}
