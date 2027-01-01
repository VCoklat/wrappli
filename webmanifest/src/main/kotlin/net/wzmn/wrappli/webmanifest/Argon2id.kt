package net.wzmn.wrappli.webmanifest

import java.nio.LongBuffer

/**
 * Argon2id (RFC 9106, version 1.3, one lane): a key from a password, made slow and large on purpose. What it works in is given
 * from outside ([Room]), since it can be a gigabyte: more than Android lets an app keep as its own objects.
 */
object Argon2id {
    /** [blocks] of 1024 bytes. Need not be empty. */
    interface Room {
        fun get(block: Int, to: LongArray)
        fun put(block: Int, from: LongArray)
    }

    /** Several pieces instead of one: a 32-bit app rarely has a gigabyte of addresses in a row. */
    class Pieces(private val pieces: List<LongBuffer>, private val perPiece: Int) : Room {
        override fun get(block: Int, to: LongArray) {
            val b = pieces[block / perPiece]; b.position(block % perPiece * WORDS); b.get(to, 0, WORDS)
        }

        override fun put(block: Int, from: LongArray) {
            val b = pieces[block / perPiece]; b.position(block % perPiece * WORDS); b.put(from, 0, WORDS)
        }
    }

    const val WORDS = 128
    private const val SLICES = 4

    /** How many blocks [memory] bytes are. */
    fun blocks(memory: Long): Int = (memory / 1024 / SLICES * SLICES).toInt()

    /** [memory] in bytes and [passes], as libsodium's crypto_pwhash takes them. [goOn]: asked now and then; false ends it. */
    fun hash(password: ByteArray, salt: ByteArray, passes: Int, memory: Long, length: Int, room: Room, goOn: () -> Boolean = { true }): ByteArray? {
        val q = blocks(memory)
        require(passes >= 1 && q >= 8 && salt.size >= 8 && length in 4..64)
        val first = Blake2b(64).apply {
            for (n in intArrayOf(1, length, (memory / 1024).toInt(), passes, 0x13, 2, password.size)) int(n)
            add(password); int(salt.size); add(salt); int(0); int(0)
        }.end()
        val now = LongArray(WORDS); val before = LongArray(WORDS); val other = LongArray(WORDS); val old = LongArray(WORDS); val r = LongArray(WORDS)
        for (i in 0..1) { words(long(first, i, 1024), now); room.put(i, now) }
        first.fill(0)
        now.copyInto(before)
        val seg = q / SLICES
        val input = LongArray(WORDS); val places = LongArray(WORDS); val zero = LongArray(WORDS)
        for (pass in 0 until passes) for (slice in 0 until SLICES) {
            if (!goOn()) return null
            // In the first half of the first pass the places do not hang on the password.
            val told = pass == 0 && slice < SLICES / 2
            if (told) {
                input.fill(0); input[0] = pass.toLong(); input[2] = slice.toLong(); input[3] = q.toLong(); input[4] = passes.toLong(); input[5] = 2
            }
            val begin = if (pass == 0 && slice == 0) 2 else 0
            if (told && begin != 0) next(input, places, zero, r)
            for (i in begin until seg) {
                val at = slice * seg + i
                if (told && i % WORDS == 0) next(input, places, zero, r)
                val j = (if (told) places[i % WORDS] else before[0]) and 0xffffffffL
                val area = if (pass == 0) at - 1 else q - seg + i - 1
                val back = (area.toLong() * ((j * j) ushr 32)) ushr 32
                val from = if (pass == 0 || slice == SLICES - 1) 0 else (slice + 1) * seg
                room.get(((from + area - 1 - back) % q).toInt(), other)
                if (pass == 0) mix(before, other, null, now, r) else { room.get(at, old); mix(before, other, old, now, r) }
                room.put(at, now)
                now.copyInto(before)
            }
        }
        val last = ByteArray(1024)
        for (i in 0 until WORDS) for (b in 0..7) last[i * 8 + b] = (before[i] ushr (8 * b)).toByte()
        for (l in arrayOf(now, before, other, old, r)) l.fill(0)
        return long(last, null, length).also { last.fill(0) }
    }

    private fun next(input: LongArray, places: LongArray, zero: LongArray, r: LongArray) {
        input[6]++
        mix(zero, input, null, places, r); mix(zero, places.copyOf(), null, places, r)
    }

    private fun words(b: ByteArray, to: LongArray) {
        for (i in 0 until WORDS) { var v = 0L; for (k in 7 downTo 0) v = (v shl 8) or (b[i * 8 + k].toLong() and 0xff); to[i] = v }
    }

    /** The hash of any length (H'). */
    private fun long(input: ByteArray, number: Int?, length: Int): ByteArray {
        fun begin(n: Int) = Blake2b(n).apply { int(length); add(input); if (number != null) { int(number); int(0) } }
        if (length <= 64) return begin(length).end()
        val out = ByteArray(length)
        var v = begin(64).end(); var at = 0
        while (length - at > 64) {
            v.copyInto(out, at, 0, 32); at += 32
            v = Blake2b(minOf(64, length - at)).apply { add(v) }.end()
        }
        v.copyInto(out, at)
        return out
    }

    private fun mix(x: LongArray, y: LongArray, with: LongArray?, out: LongArray, r: LongArray) {
        for (i in 0 until WORDS) r[i] = x[i] xor y[i]
        if (with == null) r.copyInto(out) else for (i in 0 until WORDS) out[i] = r[i] xor with[i]
        var i = 0
        while (i < 128) { round(r, i, i + 1, i + 2, i + 3, i + 4, i + 5, i + 6, i + 7, i + 8, i + 9, i + 10, i + 11, i + 12, i + 13, i + 14, i + 15); i += 16 }
        i = 0
        while (i < 16) { round(r, i, i + 1, i + 16, i + 17, i + 32, i + 33, i + 48, i + 49, i + 64, i + 65, i + 80, i + 81, i + 96, i + 97, i + 112, i + 113); i += 2 }
        for (k in 0 until WORDS) out[k] = out[k] xor r[k]
    }

    private fun round(v: LongArray, a0: Int, a1: Int, a2: Int, a3: Int, b0: Int, b1: Int, b2: Int, b3: Int, c0: Int, c1: Int, c2: Int, c3: Int, d0: Int, d1: Int, d2: Int, d3: Int) {
        g(v, a0, b0, c0, d0); g(v, a1, b1, c1, d1); g(v, a2, b2, c2, d2); g(v, a3, b3, c3, d3)
        g(v, a0, b1, c2, d3); g(v, a1, b2, c3, d0); g(v, a2, b3, c0, d1); g(v, a3, b0, c1, d2)
    }

    private fun g(v: LongArray, ia: Int, ib: Int, ic: Int, id: Int) {
        var a = v[ia]; var b = v[ib]; var c = v[ic]; var d = v[id]
        a += b + 2 * (a and 0xffffffffL) * (b and 0xffffffffL); d = d xor a; d = (d ushr 32) or (d shl 32)
        c += d + 2 * (c and 0xffffffffL) * (d and 0xffffffffL); b = b xor c; b = (b ushr 24) or (b shl 40)
        a += b + 2 * (a and 0xffffffffL) * (b and 0xffffffffL); d = d xor a; d = (d ushr 16) or (d shl 48)
        c += d + 2 * (c and 0xffffffffL) * (d and 0xffffffffL); b = b xor c; b = (b ushr 63) or (b shl 1)
        v[ia] = a; v[ib] = b; v[ic] = c; v[id] = d
    }

    /** BLAKE2b (RFC 7693) without a key. */
    internal class Blake2b(private val size: Int) {
        private val h = IV.copyOf().also { it[0] = it[0] xor 0x01010000L xor size.toLong() }
        private val part = ByteArray(128)
        private var held = 0
        private var total = 0L

        fun int(n: Int) = add(byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), (n shr 24).toByte()))

        fun add(b: ByteArray) {
            for (x in b) { if (held == 128) { total += 128; press(false); held = 0 }; part[held++] = x }
        }

        fun end(): ByteArray {
            total += held; part.fill(0, held); press(true); part.fill(0)
            return ByteArray(size) { (h[it / 8] ushr (8 * (it % 8))).toByte() }
        }

        private fun press(last: Boolean) {
            val m = LongArray(16) { i -> var v = 0L; for (k in 7 downTo 0) v = (v shl 8) or (part[i * 8 + k].toLong() and 0xff); v }
            val v = LongArray(16) { if (it < 8) h[it] else IV[it - 8] }
            v[12] = v[12] xor total
            if (last) v[14] = v[14].inv()
            fun f(a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
                v[a] += v[b] + x; v[d] = (v[d] xor v[a]).rotateRight(32); v[c] += v[d]; v[b] = (v[b] xor v[c]).rotateRight(24)
                v[a] += v[b] + y; v[d] = (v[d] xor v[a]).rotateRight(16); v[c] += v[d]; v[b] = (v[b] xor v[c]).rotateRight(63)
            }
            for (r in 0 until 12) {
                val s = ORDER[r % 10]
                fun w(i: Int) = m[s[i].digitToInt(16)]
                f(0, 4, 8, 12, w(0), w(1)); f(1, 5, 9, 13, w(2), w(3)); f(2, 6, 10, 14, w(4), w(5)); f(3, 7, 11, 15, w(6), w(7))
                f(0, 5, 10, 15, w(8), w(9)); f(1, 6, 11, 12, w(10), w(11)); f(2, 7, 8, 13, w(12), w(13)); f(3, 4, 9, 14, w(14), w(15))
            }
            for (i in 0..7) h[i] = h[i] xor v[i] xor v[i + 8]
        }
    }

    private val IV = longArrayOf(
        0x6a09e667f3bcc908, -0x4498517a7b3558c5, 0x3c6ef372fe94f82b, -0x5ab00ac5a0e2c90f,
        0x510e527fade682d1, -0x64fa9773d4c193e1, 0x1f83d9abfb41bd6b, 0x5be0cd19137e2179,
    )
    private val ORDER = listOf(
        "0123456789abcdef", "ea489fd61c02b753", "b8c052fdae367194", "7931dcbe265a40f8", "9057fe142ac3b86d",
        "2c6a0b834d75fe19", "c51fed4a0763928b", "db7ec13950f4862a", "6fe9b308c2d714a5", "a2847615fb9e3cd0",
    )
}
