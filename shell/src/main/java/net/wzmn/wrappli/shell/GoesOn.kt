package net.wzmn.wrappli.shell

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection

/**
 * A download whose line may break: it goes on where it ended, instead of from the beginning. Only where the site names the
 * very version of the file ([mark]: a strong ETag, or its date), says how long it is and sent it unpacked; the rest then has
 * to be of that version and begin at the right place, else the download fails as it would have before.
 */
internal class GoesOn(first: HttpURLConnection, private val again: (from: Long, mark: String) -> HttpURLConnection) : InputStream() {
    private val mark: String? = first.getHeaderField("ETag")?.takeIf { it.startsWith('"') } ?: first.getHeaderField("Last-Modified")
    private val size = first.contentLengthLong
    private val can = mark != null && size > 0 && first.responseCode == 200 && first.contentEncoding.let { it == null || it == "identity" }
    private var conn = first
    private var input = first.inputStream
    private var at = 0L
    private var tries = 0
    /** The user does not want it any more, perhaps while it waits for the line. */
    @Volatile private var closed = false

    override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        while (true) {
            val why = try {
                val n = input.read(b, off, len)
                if (n > 0) { at += n; tries = 0; return n }
                if (n == 0 || size <= 0 || at >= size) return n
                IOException("it ended after $at of $size bytes")
            } catch (e: IOException) { e }
            goOn(why)
        }
    }

    private fun goOn(why: IOException) {
        if (!can) throw why
        while (true) {
            if (++tries > TRIES || closed) throw why
            runCatching { input.close() }
            conn.disconnect()
            val until = System.currentTimeMillis() + minOf(1L shl tries, 30L) * 1000
            while (System.currentTimeMillis() < until) { if (closed) throw why; Thread.sleep(200) }
            try {
                val c = again(at, mark!!)
                conn = c
                val code = c.responseCode
                if (code >= 500) continue
                // Another version of it, or a site that cannot begin in the middle.
                if (code != 206 || c.getHeaderField("Content-Range")?.startsWith("bytes $at-") != true) throw Changed(why)
                input = c.inputStream
                return
            } catch (e: Changed) { throw e
            } catch (_: IOException) { }
        }
    }

    override fun close() { closed = true; runCatching { input.close() }; conn.disconnect() }

    private class Changed(why: IOException) : IOException("it cannot go on", why)

    /** In a row, with nothing received between them: about two minutes. */
    private companion object { const val TRIES = 7 }
}
