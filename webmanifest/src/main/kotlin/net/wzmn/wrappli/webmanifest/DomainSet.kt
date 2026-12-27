package net.wzmn.wrappli.webmanifest

import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.LongBuffer

/**
 * A large set of blocked domains (DNS blocklists, as RethinkDNS uses: hosts files, domain lists,
 * wildcard lists), kept small: each domain is a 64-bit hash, sorted, so an app can map the file and
 * look a host up without reading it into memory. A host is blocked when it or any domain above it
 * is in the set (a list naming `ads.example` blocks `x.ads.example` too, as a DNS blocker does).
 */
class DomainSet private constructor(private val hashes: LongBuffer) {
    val size: Int get() = hashes.limit()

    fun contains(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        var at = 0
        while (true) {
            if (find(hash(h, at))) return true
            val dot = h.indexOf('.', at)
            if (dot < 0) return false
            at = dot + 1
            // Never a whole top-level domain ("com"): lists do not mean that.
            if (h.indexOf('.', at) < 0) return false
        }
    }

    private fun find(v: Long): Boolean {
        var lo = 0
        var hi = hashes.limit() - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val m = hashes.get(mid)
            if (m < v) lo = mid + 1 else if (m > v) hi = mid - 1 else return true
        }
        return false
    }

    /** Collects domains from list files, then writes the set. */
    class Builder {
        private var a = LongArray(1 shl 16)
        private var n = 0
        val count: Int get() = n

        fun add(domain: String) {
            if (n == a.size) a = a.copyOf(a.size * 2)
            a[n++] = hash(domain, 0)
        }

        /** Adds the domain of one list line; @return whether the line held one. */
        fun addLine(line: String, format: String): Boolean = domainOf(line, format)?.also(::add) != null

        fun write(out: OutputStream): Int {
            val sorted = a.copyOf(n).also { it.sort() }
            var u = 0
            for (i in sorted.indices) if (i == 0 || sorted[i] != sorted[i - 1]) sorted[u++] = sorted[i]
            val d = DataOutputStream(out.buffered())
            d.writeInt(MAGIC)
            d.writeInt(u)
            for (i in 0 until u) d.writeLong(sorted[i])
            d.flush()
            return u
        }
    }

    companion object {
        private const val MAGIC = 0x57524453 // "WRDS"

        /** Reads a set written by [Builder.write] (a mapped file, or bytes). */
        fun read(buffer: ByteBuffer): DomainSet? {
            if (buffer.remaining() < 8 || buffer.getInt(buffer.position()) != MAGIC) return null
            val count = buffer.getInt(buffer.position() + 4)
            val longs = buffer.duplicate().apply { position(position() + 8) }.slice().asLongBuffer()
            if (longs.capacity() < count) return null
            longs.limit(count)
            return DomainSet(longs)
        }

        /** FNV-1a, 64 bits, of the host from [from] on. */
        internal fun hash(s: String, from: Int): Long {
            var h = -0x340d631b7bdddcdbL
            for (i in from until s.length) {
                var c = s[i]
                if (c in 'A'..'Z') c += 32
                h = (h xor c.code.toLong()) * 0x100000001b3L
            }
            return h
        }

        private val ADDRESSES = setOf("0.0.0.0", "127.0.0.1", "::", "::1", "0", "::0", "255.255.255.255")
        private val NOT_BLOCKED = setOf("localhost", "localhost.localdomain", "local", "broadcasthost", "ip6-localhost", "ip6-loopback", "0.0.0.0")

        private fun edge(c: Char) = c in 'a'..'z' || c in '0'..'9' || c == '_'

        /** Two labels or more, of letters, digits, "_" and "-", none starting or ending with "-". No regex: lists are long. */
        internal fun isHost(s: String): Boolean {
            var dots = 0
            var previous = '.'
            for (c in s) {
                if (c == '.') {
                    if (!edge(previous)) return false
                    dots++
                } else if (c == '-') {
                    if (previous == '.') return false
                } else if (!edge(c)) return false
                previous = c
            }
            return dots > 0 && edge(previous)
        }

        /**
         * The domain one line of a list names, by the list's format ("domains", "hosts",
         * "wildcard", "abp"), or null (comments, addresses, rules that are not a whole domain).
         */
        fun domainOf(line: String, format: String): String? {
            var s = line.substringBefore('#').trim()
            if (s.isEmpty() || s.startsWith("!") || s.startsWith("[")) return null
            when (format) {
                "hosts" -> {
                    val parts = s.split(' ', '\t').filter { it.isNotEmpty() }
                    s = if (parts.size >= 2 && parts[0] in ADDRESSES) parts[1] else if (parts.size == 1) parts[0] else return null
                }
                "abp" -> {
                    if (!s.startsWith("||") || s.contains('$') || s.contains('/') || s.contains('*')) return null
                    s = s.removePrefix("||").removeSuffix("^|").removeSuffix("^")
                }
                else -> {
                    s = s.split(' ', '\t').first()
                    s = s.removePrefix("*.").removePrefix("||").removeSuffix("^").removePrefix(".")
                }
            }
            s = s.lowercase().trimEnd('.')
            if (s in NOT_BLOCKED || !isHost(s)) return null
            // An address, not a name.
            if (s.all { it.isDigit() || it == '.' }) return null
            return s
        }
    }
}
