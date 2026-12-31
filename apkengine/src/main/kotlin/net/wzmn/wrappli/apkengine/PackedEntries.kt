package net.wzmn.wrappli.apkengine

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/** Reads a zip's deflated entries as they are, still packed; `ZipFile` only hands them out unpacked. */
class PackedEntries(file: File) : Closeable {
    private class At(val offset: Long, val packed: Int)

    private val f = RandomAccessFile(file, "r")
    private val at = HashMap<String, At>()

    init {
        try { list() } catch (e: Exception) { f.close(); throw e }
    }

    /** The list at the end of the file: where each entry is, and how long. */
    private fun list() {
        val tail = ByteArray(minOf(f.length(), 22L + 0xffff).toInt())
        f.seek(f.length() - tail.size)
        f.readFully(tail)
        val end = (tail.size - 22 downTo 0).firstOrNull { int(tail, it) == 0x06054b50 } ?: error("no zip")
        val all = ByteArray(int(tail, end + 12))
        f.seek(int(tail, end + 16).toLong() and 0xffffffffL)
        f.readFully(all)
        var p = 0
        repeat(short(tail, end + 10)) {
            check(int(all, p) == 0x02014b50) { "broken zip" }
            val name = short(all, p + 28)
            at[String(all, p + 46, name, Charsets.UTF_8)] = At(int(all, p + 42).toLong() and 0xffffffffL, int(all, p + 20))
            p += 46 + name + short(all, p + 30) + short(all, p + 32)
        }
    }

    fun read(name: String): ByteArray {
        val e = at.getValue(name)
        val head = ByteArray(30)
        f.seek(e.offset)
        f.readFully(head)
        check(int(head, 0) == 0x04034b50) { "broken zip" }
        f.seek(e.offset + 30 + short(head, 26) + short(head, 28))
        return ByteArray(e.packed).also(f::readFully)
    }

    override fun close() = f.close()

    private fun short(b: ByteArray, i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
    private fun int(b: ByteArray, i: Int) = short(b, i) or (short(b, i + 2) shl 16)
}
