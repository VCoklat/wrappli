package net.wzmn.wrappli.apkengine

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry

/**
 * Writes a zip whose uncompressed (STORED) entries start at 4-byte-aligned offsets, as
 * `zipalign` does. Android requires this for `resources.arsc` when targetSdk >= 30.
 *
 * Written by hand rather than with `ZipOutputStream`, which cannot take over what is packed already ([addPacked]): most of
 * an app is the template's, and unpacking and packing it again was nearly all the work of making one.
 *
 * Padding goes in an extra field with the id 0xD935 that apksig and zipalign use for the same job.
 * Timestamps are fixed so the same input gives the same bytes.
 */
class AlignedZipWriter(private val out: OutputStream) : AutoCloseable {
    private class Written(val name: ByteArray, val method: Int, val crc: Long, val packed: Int, val size: Int, val at: Long)

    private val written = ArrayList<Written>()
    private var count = 0L

    fun addStored(name: String, data: ByteArray, alignment: Int = 4) {
        val nameLen = name.toByteArray(Charsets.UTF_8).size
        val unpadded = count + LOCAL_HEADER_SIZE + nameLen + ALIGN_EXTRA_HEADER
        val pad = ((alignment - (unpadded % alignment)) % alignment).toInt()
        add(name, ZipEntry.STORED, CRC32().apply { update(data) }.value, data, data.size, data.size, alignmentExtra(alignment, pad))
    }

    fun addDeflated(name: String, data: ByteArray) {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        val packed = ByteArrayOutputStream(data.size / 2 + 64)
        try {
            deflater.setInput(data)
            deflater.finish()
            val buffer = ByteArray(16 * 1024)
            while (!deflater.finished()) packed.write(buffer, 0, deflater.deflate(buffer))
        } finally {
            deflater.end()
        }
        addPacked(name, packed.toByteArray(), CRC32().apply { update(data) }.value, data.size)
    }

    /** [packed]: deflated already; [crc] and [size] are those of what is in it. */
    fun addPacked(name: String, packed: ByteArray, crc: Long, size: Int) =
        add(name, ZipEntry.DEFLATED, crc, packed, packed.size, size, ByteArray(0))

    private fun add(name: String, method: Int, crc: Long, data: ByteArray, packed: Int, size: Int, extra: ByteArray) {
        val n = name.toByteArray(Charsets.UTF_8)
        written += Written(n, method, crc, packed, size, count)
        val h = Bytes(LOCAL_HEADER_SIZE)
        h.int(0x04034b50)
        h.common(written.last())
        h.short(extra.size)
        write(h.array); write(n); write(extra); write(data)
    }

    override fun close() {
        val from = count
        for (e in written) {
            val h = Bytes(46)
            h.int(0x02014b50)
            h.short(VERSION)
            h.common(e)
            // No extra field, no remark, the first disk, no attributes.
            repeat(4) { h.short(0) }
            h.int(0)
            h.int(e.at.toInt())
            write(h.array); write(e.name)
        }
        val h = Bytes(22)
        val size = count - from
        h.int(0x06054b50)
        h.int(0)
        h.short(written.size); h.short(written.size)
        h.int(size.toInt()); h.int(from.toInt())
        h.short(0)
        write(h.array)
        out.close()
    }

    /** What the header before an entry and the one in the list at the end both say, up to the length of the name. */
    private fun Bytes.common(e: Written) {
        short(VERSION)
        // The name is UTF-8.
        short(0x0800)
        short(e.method)
        short(0); short(FIXED_DATE)
        int(e.crc.toInt()); int(e.packed); int(e.size)
        short(e.name.size)
    }

    private fun write(b: ByteArray) { out.write(b); count += b.size }

    private class Bytes(size: Int) {
        val array = ByteArray(size)
        private var at = 0
        fun short(v: Int) { array[at++] = v.toByte(); array[at++] = (v shr 8).toByte() }
        fun int(v: Int) { short(v); short(v ushr 16) }
    }

    private fun alignmentExtra(alignment: Int, pad: Int): ByteArray {
        val dataSize = 2 + pad
        val b = ByteArray(4 + dataSize)
        b[0] = 0x35; b[1] = 0xD9.toByte()                       // header id 0xD935, little endian
        b[2] = (dataSize and 0xff).toByte(); b[3] = (dataSize shr 8).toByte()
        b[4] = (alignment and 0xff).toByte(); b[5] = (alignment shr 8).toByte()
        return b
    }

    companion object {
        private const val LOCAL_HEADER_SIZE = 30
        private const val ALIGN_EXTRA_HEADER = 6
        private const val VERSION = 20
        /** 2008-01-01, the value AGP uses, as a zip has it: years since 1980, month, day. */
        private const val FIXED_DATE = (28 shl 9) or (1 shl 5) or 1
    }
}
