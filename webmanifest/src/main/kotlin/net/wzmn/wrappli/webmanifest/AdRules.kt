package net.wzmn.wrappli.webmanifest

import java.nio.ByteBuffer

/**
 * The rules of filter lists (EasyList and the like) as one file, made once when the lists are downloaded
 * ([AdRulesBuilder]). An app maps it: nothing is read or parsed when the app starts, next to nothing is kept in its
 * memory, and all apps share the same pages of it. Reading the lists' text in each app ([AdFilters]) took a second or
 * more and tens of megabytes on an older phone.
 *
 * Hosts, words and names are 64-bit hashes in sorted tables, so a request looks only at the rules that name its host or
 * have a word of its address, and a page only at the hiding rules for the names it has ([Site]).
 */
class AdRules private constructor(
    private val b: ByteBuffer,
    private val importantBlock: Int = 0,
    private val importantWindow: Int = 0,
) {
    /** Rules taken from the lists. */
    val size: Int get() = b.getInt(8)

    private fun section(i: Int) = b.getInt(HEADER + 4 * i)

    /** Whether a request for [url], made by a page on [pageHost], should be refused. [kinds]: what it may be for ([kindsOf]). */
    fun blocks(url: String, pageHost: String?, kinds: Int = ANY): Boolean {
        val q = Request.of(url, pageHost, kinds) ?: return false
        if (exempt(q.page, PAGE_DOCUMENT)) return false
        if (importantBlock != 0 && foundAt(importantBlock, q)) return true
        return found(BLOCK, q) && !found(ALLOW, q)
    }

    /** An exception rule (`@@`) lets [url] through on [pageHost], whatever blocks it (except `$important`). */
    fun excepted(url: String, pageHost: String?, kinds: Int = ANY): Boolean {
        val q = Request.of(url, pageHost, kinds) ?: return false
        if (exempt(q.page, PAGE_DOCUMENT)) return true
        if (importantBlock != 0 && foundAt(importantBlock, q)) return false
        return found(ALLOW, q)
    }

    /** Whether [url] is an ad when a page on [pageHost] opens it as a window, or leaves for it (`$popup`). */
    fun blocksWindow(url: String, pageHost: String?): Boolean {
        val q = Request.of(url, pageHost, ANY) ?: return false
        if (exempt(q.page, PAGE_DOCUMENT)) return false
        if (importantWindow != 0 && foundAt(importantWindow, q)) return true
        return found(WINDOW, q) && !found(WINDOW_ALLOW, q)
    }

    /** An exception rule lets the window [url] open, whatever blocks it (except `$important`). */
    fun exceptedWindow(url: String, pageHost: String?): Boolean {
        val q = Request.of(url, pageHost, ANY) ?: return false
        if (exempt(q.page, PAGE_DOCUMENT)) return true
        if (importantWindow != 0 && foundAt(importantWindow, q)) return false
        return found(WINDOW_ALLOW, q)
    }

    /**
     * What to hide: [groups] of up to a hundred selectors each, with [SEPARATOR] between them, and whole CSS [rules]
     * (from `:style(…)`).
     */
    class Hiding(val groups: List<String>, val rules: List<String>) {
        val isEmpty: Boolean get() = groups.isEmpty() && rules.isEmpty()

        companion object {
            fun of(selectors: List<String>): Hiding {
                val (rules, plain) = selectors.partition { it.contains('{') }
                return Hiding(plain.chunked(GROUP) { it.joinToString(SEPARATOR) }, rules)
            }
        }
    }

    /** The hiding rules for pages of one host. */
    fun site(host: String): Site = Site(pageHashes(host.lowercase()))

    /**
     * What to hide on one host's pages, told in parts. The lists have tens of thousands of names of ad boxes that go for
     * every site; a page is given only those for the names it has ([named]), as putting them all into every page takes
     * longer than most pages take to show.
     */
    inner class Site internal constructor(private val page: LongArray) {
        private val off = exempt(page, PAGE_DOCUMENT) || exempt(page, PAGE_ELEMHIDE)

        /** Whether the rules for every site are used here too (`$generichide` turns them off). */
        val common: Boolean = !off && !exempt(page, PAGE_GENERICHIDE)

        private val except: Set<String> = HashSet<String>().also { out ->
            if (!off) {
                list(HIDE_EXCEPTIONS, EVERY) { c -> out += text(c) }
                for (h in page) list(HIDE_EXCEPTIONS, h) { c -> out += text(c) }
            }
        }

        /** For a page's beginning: the rules for the site itself, and unless [own] the few for every site that hang on no name. */
        fun begin(own: Boolean = false): Hiding {
            if (off) return Hiding.of(emptyList())
            val groups = ArrayList<String>()
            val rules = ArrayList<String>()
            if (common && !own) {
                list(ALWAYS, EVERY) { c ->
                    val g = text(c)
                    val kept = if (except.isEmpty()) g else g.split(SEPARATOR).filterNot { it in except }.joinToString(SEPARATOR)
                    if (kept.isNotEmpty()) groups += kept
                }
                list(ALWAYS_STYLES, EVERY) { c -> text(c).let { if (it !in except) rules += it } }
            }
            val here = LinkedHashSet<String>()
            for (h in page) list(SITE_HIDES, h) { c ->
                val selector = text(c)
                val n = b.getShort(c.skip(2)).toInt() and 0xffff
                val not = c.skip(8 * n)
                if (selector !in except && !anyOf(not, n, page)) here += selector
            }
            val site = Hiding.of(here.toList())
            return Hiding(groups + site.groups, rules + site.rules)
        }

        /** The rules for every site that hang on one of [names] ([nameOf]). */
        fun named(names: Collection<String>): Hiding {
            if (!common) return Hiding.of(emptyList())
            val out = ArrayList<String>()
            for (name in names) list(NAMED, hash(name, 0, name.length)) { c -> text(c).let { if (it !in except) out += it } }
            return Hiding.of(out)
        }
    }

    // ---------------------------------------------------------------- reading

    private class Cursor(var at: Int) {
        /** Goes on by [n] bytes; @return where it was. */
        fun skip(n: Int): Int = at.also { at += n }
    }

    private fun text(c: Cursor): String {
        val n = b.getInt(c.skip(4))
        val from = c.skip(n)
        val bytes = ByteArray(n)
        for (i in 0 until n) bytes[i] = b.get(from + i)
        return String(bytes, Charsets.UTF_8)
    }

    private inline fun listAt(tableOffset: Int, hash: Long, each: (Cursor) -> Unit) {
        val at = find(tableOffset, hash)
        if (at == 0) return
        val c = Cursor(at)
        repeat(b.getInt(c.skip(4))) { each(c) }
    }

    /** Runs [each] at every record kept under [hash] in the table [table]; it must read the whole record. */
    private inline fun list(table: Int, hash: Long, each: (Cursor) -> Unit) =
        listAt(section(table), hash, each)

    private fun find(table: Int, hash: Long): Int {
        val n = b.getInt(table)
        var lo = 0
        var hi = n - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val m = b.getLong(table + 4 + 8 * mid)
            if (m < hash) lo = mid + 1 else if (m > hash) hi = mid - 1 else return b.getInt(table + 4 + 8 * n + 4 * mid)
        }
        return 0
    }

    private fun anyOf(at: Int, n: Int, page: LongArray): Boolean {
        for (i in 0 until n) if (b.getLong(at + 8 * i) in page) return true
        return false
    }

    private fun exempt(page: LongArray?, kind: Int): Boolean {
        for (h in page ?: return false) list(PAGE_EXCEPTIONS, h) { c ->
            val kinds = b.get(c.skip(1)).toInt()
            if (applies(c, page, false, null, 0) && kinds and kind != 0) return true
        }
        return false
    }

    private fun found(table: Int, q: Request): Boolean = foundAt(section(table), q)

    private fun foundAt(tableOffset: Int, q: Request): Boolean {
        // Rules for a whole host or a path on it, then those with a word of the address, then the few with neither.
        for (h in q.hosts) listAt(tableOffset, h) { c -> if (applies(c, q.page, q.third, q, q.hostEnd)) return true }
        for (h in q.words) listAt(tableOffset, h) { c -> if (applies(c, q.page, q.third, q, 0)) return true }
        listAt(tableOffset, EVERY) { c -> if (applies(c, q.page, q.third, q, 0)) return true }
        return false
    }

    /** Reads the rule at [c] and says whether it applies to [q]'s address from [start] on ([q] null: the page alone counts). */
    private fun applies(c: Cursor, page: LongArray?, third: Boolean, q: Request?, start: Int): Boolean {
        val flags = b.get(c.skip(1)).toInt()
        val kinds = if (flags and KINDS != 0) b.get(c.skip(1)).toInt() else ANY
        val length = if (flags and PATTERN != 0) b.getShort(c.skip(2)).toInt() and 0xffff else 0
        val pattern = c.skip(length)
        val on = if (flags and DOMAINS != 0) b.getShort(c.skip(2)).toInt() and 0xffff else 0
        val onAt = c.skip(8 * on)
        val not = if (flags and DOMAINS != 0) b.getShort(c.skip(2)).toInt() and 0xffff else 0
        val notAt = c.skip(8 * not)
        if (flags and PARTY != 0 && (flags and THIRD != 0) != third) return false
        if (page == null) {
            if (on > 0) return false
        } else if (on + not > 0) {
            if (anyOf(notAt, not, page) || (on > 0 && !anyOf(onAt, on, page))) return false
        }
        if (q != null && kinds and q.kinds == 0) return false
        if (flags and PATTERN == 0 || q == null) return true
        val end = pattern + length
        val toEnd = flags and TO_END != 0
        if (flags and AT_LABEL == 0) return matches(pattern, end, q.url, start, flags and FROM_START != 0, toEnd)
        // "||ads*.example^", "||example.": at the host's beginning or after one of its dots.
        var label = q.hostAt
        while (true) {
            if (matches(pattern, end, q.url, label, true, toEnd)) return true
            val dot = q.url.indexOf('.', label)
            if (dot < 0 || dot >= q.hostEnd - 1) return false
            label = dot + 1
        }
    }

    /** `*` is anything, `^` a separator or the end of the address. */
    private fun matches(from: Int, to: Int, text: String, start: Int, fromStart: Boolean, toEnd: Boolean): Boolean {
        var p = from
        var t = start
        // Where to go on when it fails: after the last "*", one character further on.
        var star = if (fromStart) -1 else from
        var starAt = start
        while (true) {
            if (p == to) {
                if (!toEnd || t == text.length) return true
            } else {
                val c = b.get(p).toInt() and 0xff
                if (c == '*'.code) {
                    star = ++p
                    starAt = t
                    continue
                }
                if (t < text.length) {
                    val x = text[t]
                    if (if (c == '^'.code) !isWord(x) && x != '_' && x != '-' && x != '.' else x.code == c) {
                        p++
                        t++
                        continue
                    }
                } else if (c == '^'.code) {
                    p++
                    continue
                }
            }
            if (star < 0 || starAt >= text.length) return false
            t = ++starAt
            p = star
        }
    }

    /** An address in small letters, where its host is in it, and the page that asks for it. */
    private class Request(
        val url: String, val hostAt: Int, val hostEnd: Int, val hosts: LongArray, val page: LongArray?, val third: Boolean, val kinds: Int,
    ) {
        private class CachedPage(val raw: String, val hashes: LongArray, val site: String)

        /** The hashes of the address's words, worked out once for all the tables a request is looked up in. */
        val words: LongArray by lazy(LazyThreadSafetyMode.NONE) {
            var out = LongArray(16)
            var n = 0
            var start = -1
            for (i in 0..url.length) {
                val word = i < url.length && isWord(url[i])
                if (word && start < 0) start = i
                if (!word && start >= 0) {
                    if (i - start >= 3) {
                        if (n == out.size) out = out.copyOf(n * 2)
                        out[n++] = wordHash(url, start, i)
                    }
                    start = -1
                }
            }
            out.copyOf(n)
        }

        companion object {
            // Lock-free: nearly all concurrent subresource requests of a page share one host.
            @Volatile private var last: CachedPage? = null

            fun of(address: String, pageHost: String?, kinds: Int): Request? {
                val url = address.lowercase()
                val s = url.indexOf("://").takeIf { it > 0 } ?: return null
                var at = s + 3
                var end = at
                while (end < url.length && url[end] != '/' && url[end] != '?' && url[end] != '#') {
                    if (url[end] == '@') at = end + 1
                    end++
                }
                // The port belongs to what follows the host.
                val colon = if (at < end && url[at] == '[') url.indexOf(']', at).let { if (it < 0) -1 else it + 1 } else url.indexOf(':', at)
                if (colon in at until end) end = colon
                if (end == at) return null
                val host = url.substring(at, end)
                if (pageHost == null) return Request(url, at, end, suffixHashes(host), null, false, kinds)
                val cached = last
                val p = if (cached != null && cached.raw == pageHost) cached else {
                    val page = pageHost.lowercase()
                    CachedPage(pageHost, pageHashes(page), AdFilters.registrable(page)).also { last = it }
                }
                return Request(url, at, end, suffixHashes(host), p.hashes, AdFilters.registrable(host) != p.site, kinds)
            }
        }
    }

    companion object {
        const val SEPARATOR = "\u0001"
        internal const val GROUP = 100
        internal const val MAGIC = 0x57524152 // "WRAR"
        internal const val VERSION = 1
        internal const val HEADER = 12
        /** Optional tail marker for `$important` tables (ignored by older v1 readers). */
        internal const val TRAILER_MAGIC = 0x5752494D // "WRIM"
        internal const val TRAILER_BYTES = 12

        // The tables.
        internal const val BLOCK = 0
        internal const val ALLOW = 1
        internal const val WINDOW = 2
        internal const val WINDOW_ALLOW = 3
        internal const val PAGE_EXCEPTIONS = 4
        internal const val ALWAYS = 5
        internal const val ALWAYS_STYLES = 6
        internal const val NAMED = 7
        internal const val SITE_HIDES = 8
        internal const val HIDE_EXCEPTIONS = 9
        internal const val SECTIONS = 10

        /** What is kept under no name of its own. */
        internal const val EVERY = 0L

        internal const val PAGE_DOCUMENT = 1
        internal const val PAGE_ELEMHIDE = 2
        internal const val PAGE_GENERICHIDE = 4

        internal const val PATTERN = 1
        internal const val DOMAINS = 2
        internal const val PARTY = 4
        internal const val THIRD = 8
        internal const val FROM_START = 16
        internal const val TO_END = 32
        internal const val AT_LABEL = 64
        internal const val KINDS = 128

        // What a request is for.
        internal const val SCRIPT = 1
        internal const val IMAGE = 2
        internal const val STYLE = 4
        internal const val FRAME = 8
        internal const val MEDIA = 16
        internal const val FONT = 32
        internal const val FETCH = 64
        internal const val OTHER = 128
        const val ANY = 255

        /** What a request may be for, as far as its `Accept` header tells: the app is not told in another way. */
        fun kindsOf(accept: String?): Int = when {
            accept == null -> ANY
            accept.startsWith("image/") -> IMAGE
            accept.startsWith("text/css") -> STYLE
            accept.startsWith("text/html") -> FRAME or FETCH
            accept == "*/*" -> SCRIPT or MEDIA or FONT or FETCH or OTHER
            else -> ANY
        }

        /** Reads what [AdRulesBuilder.write] made (a mapped file, or bytes); null when it is something else. */
        fun read(buffer: ByteBuffer): AdRules? {
            val b = buffer.slice()
            val minOffset = HEADER + 4 * SECTIONS
            if (b.capacity() < minOffset || b.getInt(0) != MAGIC || b.getInt(4) != VERSION) return null
            for (i in 0 until SECTIONS) if (b.getInt(HEADER + 4 * i) !in minOffset..b.capacity() - 4) return null
            var impBlock = 0
            var impWindow = 0
            if (b.capacity() >= minOffset + TRAILER_BYTES && b.getInt(b.capacity() - 4) == TRAILER_MAGIC) {
                val maxTail = b.capacity() - TRAILER_BYTES - 4
                val bOff = b.getInt(b.capacity() - TRAILER_BYTES)
                val wOff = b.getInt(b.capacity() - TRAILER_BYTES + 4)
                if ((bOff == 0 || bOff in minOffset..maxTail) && (wOff == 0 || wOff in minOffset..maxTail)) {
                    impBlock = bOff
                    impWindow = wOff
                }
            }
            return AdRules(b, impBlock, impWindow)
        }

        internal fun isWord(c: Char) = c in 'a'..'z' || c in '0'..'9' || c == '%'

        internal fun hash(s: String, from: Int, to: Int): Long = hash(-0x340d631b7bdddcdbL, s, from, to)

        /** Words are kept apart from hosts in the same table. */
        internal fun wordHash(s: String, from: Int, to: Int): Long = hash(0x2f0b4c47a3e6d11bL, s, from, to)

        private fun hash(seed: Long, s: String, from: Int, to: Int): Long {
            var h = seed
            for (i in from until to) h = (h xor s[i].code.toLong()) * 0x100000001b3L
            return h
        }

        /** "a.b.c" → the hashes of a.b.c, b.c and c. */
        private fun suffixHashes(host: String): LongArray {
            val out = LongArray(1 + host.count { it == '.' })
            var at = 0
            for (i in out.indices) {
                out[i] = hash(host, at, host.length)
                at = host.indexOf('.', at) + 1
            }
            return out
        }

        /** Also as lists name a site that keeps changing its ending: "www.manga.co.id" → "www.manga.*", "manga.*". */
        private fun pageHashes(host: String): LongArray {
            val name = host.length - AdFilters.registrable(host).let { it.length - it.indexOf('.') }
            if (name <= 0 || name >= host.length || host[name] != '.') return suffixHashes(host)
            val open = host.substring(0, name) + ".*"
            return suffixHashes(host) + suffixHashes(open).let { it.copyOf(it.size - 1) }
        }
    }
}
