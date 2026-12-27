package net.wzmn.wrappli.webmanifest

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream

/**
 * Makes the file that [AdRules] reads out of filter lists, line by line: the lists are never whole in memory.
 *
 * Understood is what [AdFilters] understands (address rules, exceptions, `third-party`, `domain=`, page exceptions,
 * hiding) and besides: rules for windows (`popup`), hosts written in part (`||ads*.example^`, `||example.`), sites with
 * any ending (`manga.*`), `!#if` parts, rules taken back (`badfilter`) and `:-abp-has()`. As there, rules with anything
 * else are left out: better to miss an ad than to break a page.
 *
 * [known]: hosts that are refused as a whole already (by the domain lists); plain rules for them are left out.
 */
class AdRulesBuilder(private val known: (String) -> Boolean = { false }) {
    private val tables = Array(AdRules.SECTIONS) { Table() }
    /** `$important` rules appended at the file's tail so older v1 readers keep working unchanged. */
    private val importantBlock = Table()
    private val importantWindow = Table()
    private val common = LinkedHashSet<String>()
    private val neverCommon = HashSet<String>()
    /** Rules taken back by a list (`badfilter`), as hashes of their lines. */
    private val takenBack = HashSet<Long>()
    /** The `!#if` parts around the line: whether each is used. */
    private val parts = ArrayList<Boolean>()

    /** Rules taken so far. */
    var size = 0
        private set

    /** One line of a list. */
    fun add(raw: String) {
        val line = raw.trim()
        if (line.startsWith("!#")) { condition(line.substring(2).trim()); return }
        if (parts.contains(false) || line.isEmpty() || line[0] == '!' || line[0] == '[' || line.startsWith("# ")) return
        if (hiding(line)) return
        address(line)
    }

    /** A list ended: what it left open does not go on into the next. */
    fun endOfList() = parts.clear()

    private fun condition(s: String) {
        when {
            s.startsWith("if") -> parts += holds(s.substring(2))
            s == "else" -> if (parts.isNotEmpty()) parts[parts.size - 1] = !parts.last()
            s == "endif" -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
        }
    }

    // ---------------------------------------------------------------- hiding

    /** `##.ad`, `site.example##.ad`, `site.example#@#.ad`; @return false when [line] is no rule of that kind. */
    private fun hiding(line: String): Boolean {
        val at = line.indexOf('#')
        if (at < 0) return false
        // What starts with "#" and is none of these is a remark.
        for (i in 0 until at) if (line[i] == '/' || line[i] == '|' || line[i] == '$' || line[i] == '@') return false
        val second = line.indexOf('#', at + 1)
        if (second < 0 || second - at > 3) return at == 0
        val mark = line.substring(at + 1, second)
        if (mark !in MARKS) return at == 0
        var selector = line.substring(second + 1).trim()
        if (mark == "?" || mark == "@?") selector = selector.replace(":-abp-has(", ":has(")
        else if (mark.isNotEmpty() && mark != "@") return true
        if (selector.isEmpty() || selector.startsWith("+js(") || selector.startsWith("^")) return true
        // "selector:style(declarations)": a style for it rather than hiding it, kept as a CSS rule.
        selector = AdFilters.styleRule(selector) ?: if (selector.contains(":style(")) return true else selector
        if (EXTENDED.any { selector.substringBefore('{').contains(it) }) return true
        val domains = line.substring(0, at).split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val on = domains.filterNot { it.startsWith("~") }
        val notOn = domains.filter { it.startsWith("~") }.map { it.substring(1) }
        if (mark.startsWith("@")) {
            if (on.isEmpty()) neverCommon += selector
            for (h in on.map(::hash).ifEmpty { listOf(AdRules.EVERY) }) tables[AdRules.HIDE_EXCEPTIONS].add(h, textRecord(selector))
        } else if (on.isEmpty()) {
            common += selector
            for (d in notOn) tables[AdRules.HIDE_EXCEPTIONS].add(hash(d), textRecord(selector))
        } else {
            val record = record {
                text(selector)
                hosts(notOn)
            }
            for (d in on) tables[AdRules.SITE_HIDES].add(hash(d), record)
        }
        size++
        return true
    }

    // ---------------------------------------------------------------- addresses

    private fun address(line: String) {
        val exception = line.startsWith("@@")
        var body = if (exception) line.substring(2) else line
        // A regular expression (/…/): left out.
        if (body.startsWith("/") && body.endsWith("/") && body.length > 2) return
        var options = emptyList<String>()
        val dollar = body.lastIndexOf('$')
        if (dollar >= 0) {
            options = body.substring(dollar + 1).split(',').map { it.trim().lowercase() }
            if ("badfilter" in options) {
                val rest = options.filter { it != "badfilter" }
                takenBack += lineHash((if (exception) "@@" else "") + body.substring(0, dollar), rest)
                return
            }
            body = body.substring(0, dollar)
        }
        if (body.startsWith("/") && body.endsWith("/") && body.length > 2) return
        var third: Boolean? = null
        val on = LinkedHashSet<String>()
        val notOn = LinkedHashSet<String>()
        var page = 0
        var window = false
        var important = false
        // What the rule is for (with "~": all but that), and whether it is for anything the app never sees.
        var kinds = 0
        var not = 0
        var unseen = false
        for (o in options) {
            val name = o.substringBefore('=')
            when {
                o.isEmpty() || o == "match-case" -> Unit
                o == "important" -> important = true
                o in THIRD_PARTY -> third = true
                o in FIRST_PARTY -> third = false
                name == "domain" || name == "from" -> for (d in o.substringAfter('=').split('|')) {
                    if (d.startsWith("/")) return
                    if (d.startsWith("~")) notOn += d.substring(1) else if (d.isNotEmpty()) on += d
                }
                o in KINDS -> kinds = kinds or KINDS.getValue(o)
                o.startsWith("~") && o.substring(1) in KINDS -> not = not or KINDS.getValue(o.substring(1))
                o in UNSEEN -> unseen = true
                o.startsWith("~") && (o.substring(1) in UNSEEN || o == "~popup" || o == "~document") -> Unit
                o == "popup" || (!exception && (o == "document" || o == "doc")) -> window = true
                o == "all" && !exception -> { window = true; kinds = AdRules.ANY }
                exception && (o == "document" || o == "doc") -> page = page or AdRules.PAGE_DOCUMENT
                exception && (o == "elemhide" || o == "ehide") -> page = page or AdRules.PAGE_ELEMHIDE
                exception && (o == "generichide" || o == "ghide") -> page = page or AdRules.PAGE_GENERICHIDE
                else -> return
            }
        }
        val request = kinds != 0 || !(window || unseen)
        if (kinds == 0) kinds = AdRules.ANY and not.inv()
        if (body.isEmpty() || (!request && !window && page == 0)) return
        val taken = if (options.isEmpty()) lineHash(line, options) else lineHash((if (exception) "@@" else "") + body, options)
        if (page != 0) {
            val host = hostOf(body)?.first ?: openHost(body) ?: return
            val rule = ruleRecord(null, 0, AdRules.ANY, third, on, notOn) ?: return
            tables[AdRules.PAGE_EXCEPTIONS].add(hash(host), record { writeByte(page); write(rule) }, taken)
            size++
            return
        }
        val whole = hostOf(body)
        val key: Long
        val rule: ByteArray?
        if (whole != null) {
            val (host, rest) = whole
            val pattern = rest.takeUnless { it.isEmpty() || it == "^" || it == "^|" }
            if (!exception && !important && !window && pattern == null && on.isEmpty() && notOn.isEmpty() && third != false && known(host)) return
            key = hash(host)
            rule = ruleRecord(pattern, AdRules.FROM_START, kinds, third, on, notOn)
        } else {
            val label = body.startsWith("||")
            val pattern = if (label) body.substring(2) else body
            // Too short to mean anything ("ad", "*").
            if (pattern.length < 4 && !pattern.startsWith("|")) return
            key = bestWord(if (label) "|$pattern" else pattern)
            rule = ruleRecord(pattern, if (label) AdRules.AT_LABEL else 0, kinds, third, on, notOn)
        }
        if (rule == null) return
        if (request) {
            tables[if (exception) AdRules.ALLOW else AdRules.BLOCK].add(key, rule, taken)
            if (!exception && important) importantBlock.add(key, rule, taken)
        }
        if (window) {
            tables[if (exception) AdRules.WINDOW_ALLOW else AdRules.WINDOW].add(key, rule, taken)
            if (!exception && important) importantWindow.add(key, rule, taken)
        }
        size++
    }

    /** A line's hash that does not depend on the order of its options. */
    private fun lineHash(rule: String, options: List<String>): Long {
        val s = rule.lowercase() + options.filter { it.isNotEmpty() }.sorted().joinToString(",", "$")
        return AdRules.wordHash(s, 0, s.length)
    }

    /** `||host^…` → host and what follows it; null for any other rule, or a host written in part. */
    private fun hostOf(body: String): Pair<String, String>? {
        if (!body.startsWith("||")) return null
        val s = body.substring(2)
        val end = s.indexOfFirst { it == '^' || it == '/' || it == '*' || it == '|' || it == '?' || it == ':' }.let { if (it < 0) s.length else it }
        val host = s.substring(0, end).lowercase()
        if (host.isEmpty() || host.endsWith(".") || !host.contains('.') || (end < s.length && s[end] == '*')) return null
        return host to s.substring(end)
    }

    /** `||manga.*^` → "manga.*", for page exceptions. */
    private fun openHost(body: String): String? =
        body.removePrefix("||").removeSuffix("^").lowercase().takeIf { body.startsWith("||") && it.endsWith(".*") && it.indexOf('*') == it.length - 1 && !it.contains('/') }

    /**
     * The hash of a word that every matching address has whole (letters and digits, with something else on both sides),
     * so that a request only looks at the rules whose word it has.
     */
    private fun bestWord(pattern: String): Long {
        val p = pattern.lowercase()
        var from = 0
        var to = 0
        var best = 0
        var i = 0
        while (i < p.length) {
            if (!AdRules.isWord(p[i])) { i++; continue }
            val start = i
            while (i < p.length && AdRules.isWord(p[i])) i++
            // At the pattern's edge, or next to a *, the address may have more letters there.
            if (start == 0 || i == p.length || p[start - 1] == '*' || p[i] == '*') continue
            if (i - start < 3) continue
            // One that nearly every address has only when there is no other.
            val worth = if (p.substring(start, i) in EVERYWHERE) 1 else i - start
            if (worth > best) { best = worth; from = start; to = i }
        }
        return if (to == 0) AdRules.EVERY else AdRules.wordHash(p, from, to)
    }

    /** One address rule; null when no address could match it (characters that addresses never have as they are). */
    private fun ruleRecord(pattern: String?, from: Int, kinds: Int, third: Boolean?, on: Set<String>, notOn: Set<String>): ByteArray? {
        var p = pattern?.lowercase()
        var flags = 0
        if (p != null) {
            flags = AdRules.PATTERN or from
            if (from == 0 && p.startsWith("|")) {
                flags = flags or AdRules.FROM_START
                p = p.substring(1)
            }
            if (p.endsWith("|")) {
                flags = flags or AdRules.TO_END
                p = p.dropLast(1)
            }
            if (p.any { it.code > 0x7f } || p.length > 0xffff) return null
        }
        if (on.isNotEmpty() || notOn.isNotEmpty()) flags = flags or AdRules.DOMAINS
        if (third != null) flags = flags or AdRules.PARTY or (if (third) AdRules.THIRD else 0)
        if (kinds != AdRules.ANY) flags = flags or AdRules.KINDS
        return record {
            writeByte(flags)
            if (kinds != AdRules.ANY) writeByte(kinds)
            if (p != null) {
                writeShort(p.length)
                write(p.toByteArray(Charsets.US_ASCII))
            }
            if (flags and AdRules.DOMAINS != 0) {
                hosts(on)
                hosts(notOn)
            }
        }
    }

    // ---------------------------------------------------------------- writing

    /** Writes the file; nothing can be added after it. */
    fun write(out: OutputStream) {
        val (rules, plain) = common.filterNot { it in neverCommon }.partition { it.contains('{') }
        val (always, named) = plain.map { nameOf(it) to it }.partition { it.first == null }
        for (g in always.chunked(AdRules.GROUP)) tables[AdRules.ALWAYS].add(AdRules.EVERY, textRecord(g.joinToString(AdRules.SEPARATOR) { it.second }))
        for (r in rules) tables[AdRules.ALWAYS_STYLES].add(AdRules.EVERY, textRecord(r))
        for ((name, selector) in named) tables[AdRules.NAMED].add(hash(name!!), textRecord(selector))
        common.clear()
        val d = DataOutputStream(out.buffered(1 shl 16))
        d.writeInt(AdRules.MAGIC)
        d.writeInt(AdRules.VERSION)
        d.writeInt(size)
        // Each table's records come before its index, which is where the table is said to be.
        var at = AdRules.HEADER + 4 * AdRules.SECTIONS
        for (t in tables) {
            t.prepare(takenBack)
            d.writeInt(at + t.indexAt)
            at += t.length
        }
        for (t in tables) t.write(d)
        importantBlock.prepare(takenBack)
        importantWindow.prepare(takenBack)
        if (!importantBlock.isEmpty || !importantWindow.isEmpty) {
            val bOff = if (importantBlock.isEmpty) 0 else {
                val start = d.size()
                importantBlock.write(d)
                start + importantBlock.indexAt
            }
            val wOff = if (importantWindow.isEmpty) 0 else {
                val start = d.size()
                importantWindow.write(d)
                start + importantWindow.indexAt
            }
            d.writeInt(bOff)
            d.writeInt(wOff)
            d.writeInt(AdRules.TRAILER_MAGIC)
        }
        d.flush()
    }

    /** Exposes the backing array directly so writing large tables does not allocate a duplicate copy. */
    private class RawBuffer : ByteArrayOutputStream() {
        val raw: ByteArray get() = buf
    }

    /** Records one after another, each with the hash it is found under: far smaller in memory than an object for each. */
    private class Table {
        private val bytes = RawBuffer()
        private var hashes = LongArray(256)
        private var lines = LongArray(256)
        private var ends = IntArray(256)
        private var n = 0

        /** The records in the order of the file, the hashes they are under, and how many are under each. */
        private var order = IntArray(0)
        private var keys = LongArray(0)
        private var counts = IntArray(0)

        /** Where the table's index will be, counted from the table's beginning, and how long the whole will be. */
        var indexAt = 0
            private set
        var length = 0
            private set
        val isEmpty: Boolean get() = keys.isEmpty()

        fun add(hash: Long, record: ByteArray, line: Long = 0) {
            if (n == ends.size) {
                hashes = hashes.copyOf(n * 2)
                lines = lines.copyOf(n * 2)
                ends = ends.copyOf(n * 2)
            }
            hashes[n] = hash
            lines[n] = line
            bytes.write(record)
            ends[n++] = bytes.size()
        }

        fun prepare(takenBack: Set<Long>) {
            order = sorted(IntArray(n) { it }.filter { lines[it] == 0L || lines[it] !in takenBack }.toIntArray())
            var different = 0
            for (i in order.indices) if (i == 0 || hashes[order[i]] != hashes[order[i - 1]]) different++
            keys = LongArray(different)
            counts = IntArray(different)
            var k = -1
            indexAt = 4 * different
            for (r in order) {
                if (k < 0 || hashes[r] != keys[k]) keys[++k] = hashes[r]
                counts[k]++
                indexAt += ends[r] - from(r)
            }
            length = indexAt + 4 + 12 * different
        }

        private fun from(r: Int) = if (r == 0) 0 else ends[r - 1]

        /** [d] has written the file from its beginning, so its size is the place in it. */
        fun write(d: DataOutputStream) {
            val all = bytes.raw
            val places = IntArray(keys.size)
            var i = 0
            for (k in keys.indices) {
                places[k] = d.size()
                d.writeInt(counts[k])
                repeat(counts[k]) {
                    val r = order[i++]
                    d.write(all, from(r), ends[r] - from(r))
                }
            }
            d.writeInt(keys.size)
            for (k in keys) d.writeLong(k)
            for (p in places) d.writeInt(p)
        }

        /** Sorted by hash, those with the same one in the order they came. */
        private fun sorted(a: IntArray): IntArray {
            var from = a
            var to = IntArray(a.size)
            var width = 1
            while (width < a.size) {
                var lo = 0
                while (lo < a.size) {
                    val mid = minOf(lo + width, a.size)
                    val hi = minOf(lo + 2 * width, a.size)
                    var l = lo
                    var r = mid
                    for (k in lo until hi) to[k] = if (l < mid && (r >= hi || hashes[from[l]] <= hashes[from[r]])) from[l++] else from[r++]
                    lo = hi
                }
                val t = from
                from = to
                to = t
                width *= 2
            }
            return from
        }
    }

    companion object {
        private val MARKS = setOf("", "@", "?", "@?", "$", "@$", "%", "@%")
        private val THIRD_PARTY = setOf("third-party", "3p", "strict3p")
        private val FIRST_PARTY = setOf("~third-party", "~3p", "first-party", "1p", "strict1p")

        private val KINDS = mapOf(
            "script" to AdRules.SCRIPT, "js" to AdRules.SCRIPT, "image" to AdRules.IMAGE, "img" to AdRules.IMAGE,
            "stylesheet" to AdRules.STYLE, "css" to AdRules.STYLE, "subdocument" to AdRules.FRAME, "frame" to AdRules.FRAME,
            "media" to AdRules.MEDIA, "font" to AdRules.FONT, "xmlhttprequest" to AdRules.FETCH, "xhr" to AdRules.FETCH,
            "fetch" to AdRules.FETCH, "other" to AdRules.OTHER, "object" to AdRules.OTHER, "object-subrequest" to AdRules.OTHER,
        )
        /** Kinds of requests that never pass through the app (`shouldInterceptRequest`). */
        private val UNSEEN = setOf("websocket", "webrtc", "ping", "beacon")

        private val EVERYWHERE = setOf("http", "https", "www", "com", "net", "org", "html", "php", "img", "images", "static", "assets", "cdn")

        /** Selectors only some blockers understand; the page would reject the whole rule. */
        private val EXTENDED = listOf(
            ":-abp-", ":has-text(", ":contains(", ":xpath(", ":matches-css", ":upward(", ":remove(", ":style(", ":min-text-length(",
            ":watch-attr(", ":matches-path(", ":others(", ":if(", ":if-not(", ":nth-ancestor(", ":matches-attr(", ":matches-prop(",
            ":matches-media(", ":remove-attr(", ":remove-class(", ":matches-property(", ":shadow(", ":matches-attribute(",
        )

        /** What the lists' `!#if` may ask that is so here: an app on a phone, on Chrome's engine, that takes style sheets. */
        private val TRUE_HERE = setOf("env_chromium", "env_mobile", "env_mv2", "ext_ublock", "cap_user_stylesheet", "true")

        /** `env_mobile && !env_firefox`, without brackets. */
        internal fun holds(condition: String): Boolean = condition.split("||").any { all ->
            all.split("&&").all { one ->
                val s = one.trim().trim('(', ')').trim()
                if (s.startsWith("!")) s.substring(1).trim(' ', '(') !in TRUE_HERE else s in TRUE_HERE
            }
        }

        /** How much of a link's address, a title or a picture's description makes its name ([nameOf]). */
        const val START = 4
        private val VALUE = Regex("""^(href|title|alt)(\^?=)["']([^"']*)["'](?: ?i)?$""")

        /**
         * What a page must have for [selector] to match anything in it: a class (".ad"), an id ("#ad"), or the beginning
         * of a link's address ("^hads." for https://ads.example), of a title ("^t") or of a picture's description
         * ("^a"). Null when it hangs on nothing like that.
         */
        fun nameOf(selector: String): String? {
            var depth = 0
            var i = 0
            var name: String? = null
            var value: String? = null
            while (i < selector.length) {
                val c = selector[i]
                when {
                    c == '\\' -> i++
                    // More than one selector: not taken apart.
                    c == ',' && depth == 0 -> return null
                    c == '"' || c == '\'' -> {
                        i = selector.indexOf(c, i + 1)
                        if (i < 0) return null
                    }
                    c == '(' -> depth++
                    c == ')' -> depth--
                    c == '[' -> {
                        var end = i + 1
                        while (end < selector.length && selector[end] != ']') {
                            if (selector[end] == '"' || selector[end] == '\'') end = selector.indexOf(selector[end], end + 1).also { if (it < 0) return null }
                            end++
                        }
                        if (depth == 0 && value == null) value = VALUE.find(selector.substring(i + 1, minOf(end, selector.length)))?.let(::beginning)
                        i = end
                    }
                    (c == '.' || c == '#') && depth == 0 && name == null -> {
                        var end = i + 1
                        while (end < selector.length && (selector[end].isLetterOrDigit() || selector[end] == '-' || selector[end] == '_' || selector[end].code > 0x7f)) end++
                        // Written with escapes ("\:", "\31 ").
                        if (end == i + 1 || (end < selector.length && selector[end] == '\\')) return null
                        name = selector.substring(i, end)
                        i = end - 1
                    }
                }
                i++
            }
            return name ?: value
        }

        private fun beginning(m: MatchResult): String? {
            val (attribute, _, text) = m.destructured
            if (attribute != "href") return text.lowercase().takeIf { it.length >= START }?.let { "^${attribute[0]}${it.substring(0, START)}" }
            val address = text.lowercase().substringAfter("://", "")
            if (address.length < START || (!text.startsWith("http://") && !text.startsWith("https://"))) return null
            return "^h" + address.substring(0, START)
        }

        private fun hash(s: String) = AdRules.hash(s, 0, s.length)

        private inline fun record(write: DataOutputStream.() -> Unit): ByteArray =
            ByteArrayOutputStream().also { o -> DataOutputStream(o).run { write(); flush() } }.toByteArray()

        private fun textRecord(s: String): ByteArray = record { text(s) }

        private fun DataOutputStream.text(s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            writeInt(bytes.size)
            write(bytes)
        }

        private fun DataOutputStream.hosts(hosts: Collection<String>) {
            writeShort(hosts.size)
            for (h in hosts) writeLong(hash(h))
        }
    }
}
