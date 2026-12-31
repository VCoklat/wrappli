package net.wzmn.wrappli.webmanifest

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Whether a kept copy of a site's answer may be used, as browsers decide it (RFC 9111): for how long
 * it needs no question to the site at all, and how to ask the site for "only if it changed".
 *
 * [headers]: the answer's own headers, [storedAt]: when it came (ms). [vary]: the request's values of the
 * headers named in the answer's `Vary`, as they were then ([varyOf]).
 */
class HttpCopy(headers: Map<String, String>, private val storedAt: Long, private val vary: Map<String, String> = emptyMap()) {
    private val h = headers.mapKeys { it.key.lowercase() }
    private val cacheControl = h["cache-control"].orEmpty().lowercase().split(',').map { it.trim() }
    // Each date is read once, when first needed: a kept copy is asked about on every request.
    private val dateAt by lazy(LazyThreadSafetyMode.PUBLICATION) { time(h["date"]) }
    private val expiresAt by lazy(LazyThreadSafetyMode.PUBLICATION) { time(h["expires"]) }
    private val modifiedAt by lazy(LazyThreadSafetyMode.PUBLICATION) { time(h["last-modified"]) }

    private fun has(name: String) = cacheControl.any { it == name || it.startsWith("$name=") }

    private fun seconds(name: String): Long? = cacheControl.firstOrNull { it.startsWith("$name=") }
        ?.substringAfter('=')?.trim('"', ' ')?.toLongOrNull()?.coerceAtLeast(0)

    /** Named so by the site: a file that never changes at its address (also not asked about on a reload). */
    val immutable: Boolean get() = has("immutable") && (seconds("max-age") ?: 0) > 0

    /** How long the answer stays fresh from the moment the site made it. [page]: only what the site says itself, no guess. */
    private fun lifetimeMs(page: Boolean): Long {
        if (has("no-store") || has("no-cache")) return 0
        seconds("max-age")?.let { return it * 1000 }
        val date = dateAt ?: storedAt
        if (h["expires"] != null) return ((expiresAt ?: return 0) - date).coerceAtLeast(0)
        if (page) return 0
        // No word from the site: a tenth of the file's age when it came, as browsers guess; a day at most.
        val modified = modifiedAt ?: return 0
        return ((date - modified) / 10).coerceIn(0, DAY_MS)
    }

    private fun ageMs(now: Long): Long {
        // The answer may have waited in a cache on the way (Age), or been made some time before it came (Date).
        val made = dateAt?.let { storedAt - it } ?: 0
        return maxOf((h["age"]?.trim()?.toLongOrNull() ?: 0) * 1000, made, 0) + (now - storedAt)
    }

    /** The copy can be shown without asking the site. [reload]: the user asked for the page again. */
    fun fresh(now: Long, page: Boolean, reload: Boolean, request: Map<String, String>): Boolean {
        if (reload && !immutable) return false
        if (now < storedAt || !matches(request) || variesByUser()) return false
        if (request.any { (k, v) -> asksAnew(k.lowercase(), v.lowercase()) }) return false
        return ageMs(now) < lifetimeMs(page)
    }

    /**
     * Subresource (never a main page) whose server explicitly allowed `stale-while-revalidate`: may
     * be served immediately while refreshed in the background.
     */
    fun staleWhileRevalidate(now: Long, page: Boolean, reload: Boolean, request: Map<String, String>): Boolean {
        if (page || reload || now < storedAt || has("no-store") || has("no-cache") || has("private")) return false
        val swr = seconds("stale-while-revalidate")?.takeIf { it > 0 } ?: return false
        if (!matches(request) || variesByUser()) return false
        if (request.any { (k, v) -> asksAnew(k.lowercase(), v.lowercase()) }) return false
        val life = lifetimeMs(false)
        if (life <= 0) return false
        val age = ageMs(now)
        return age >= life && age < life + swr * 1000
    }

    /**
     * On a slow line: an old copy of a picture or a font that is the same for everybody and at most a month old, shown
     * while the site is asked about it.
     */
    fun goodEnough(now: Long, reload: Boolean, request: Map<String, String>): Boolean =
        !reload && now >= storedAt && now - storedAt < 30 * DAY_MS &&
            !has("no-store") && !has("no-cache") && !has("private") && matches(request) && !variesByUser() &&
            request.none { (k, v) -> asksAnew(k.lowercase(), v.lowercase()) }

    /** Request headers that ask for the file only if it changed (answer 304 otherwise); empty when the copy cannot be asked about. */
    fun conditions(request: Map<String, String>): Map<String, String> {
        if (!matches(request)) return emptyMap()
        val out = LinkedHashMap<String, String>()
        h["etag"]?.takeIf { it.isNotBlank() }?.let { out["If-None-Match"] = it }
        h["last-modified"]?.takeIf { modifiedAt != null }?.let { out["If-Modified-Since"] = it }
        return out
    }

    /** Asked for in the same form as then (a site may answer a picture request and a page request differently). */
    private fun matches(request: Map<String, String>): Boolean {
        val names = varyNames(h["vary"])
        if ("*" in names) return false
        val asked = varyOf(h["vary"], request)
        return names.none { it !in USER_HEADERS && asked[it].orEmpty() != vary[it].orEmpty() }
    }

    /** The page itself wants the site's word (a feed it looks at again, a page behind a password). */
    private fun asksAnew(name: String, value: String) = name == "authorization" || (name == "pragma" && "no-cache" in value) ||
        (name == "cache-control" && listOf("no-cache", "no-store", "max-age=0").any { it in value })

    private fun variesByUser() = varyNames(h["vary"]).any { it in USER_HEADERS }

    companion object {
        const val DAY_MS = 86_400_000L

        /** Different for each visitor: such an answer is always asked about first. */
        private val USER_HEADERS = setOf("cookie", "authorization")

        private fun varyNames(v: String?) = v.orEmpty().lowercase().split(',').map { it.trim() }
            // Compression is undone before the copy is kept.
            .filter { it.isNotEmpty() && it != "accept-encoding" }

        /** What to remember of [request] for an answer with this `Vary` header. */
        fun varyOf(vary: String?, request: Map<String, String>): Map<String, String> {
            val asked = request.mapKeys { it.key.lowercase() }
            return varyNames(vary).filter { it != "*" && it !in USER_HEADERS }.associateWith { asked[it].orEmpty() }
        }

        /** The kept headers after a "not changed" answer: its own win (a new date, a new lifetime). */
        fun refreshed(kept: Map<String, String>, notChanged: Map<String, String>): Map<String, String> {
            val out = LinkedHashMap(kept.mapKeys { it.key.lowercase() })
            for ((k, v) in notChanged) if (k.lowercase() in REFRESHED) out[k.lowercase()] = v
            if (notChanged.keys.none { it.equals("age", true) }) out.remove("age")
            return out
        }

        private val REFRESHED = setOf("cache-control", "date", "expires", "etag", "last-modified", "age", "vary")

        /** An HTTP date in ms; null when it is none ("0", "-1"). */
        fun time(v: String?): Long? {
            if (v.isNullOrBlank()) return null
            return runCatching {
                SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT"); isLenient = false }.parse(v.trim())?.time
            }.getOrNull()
        }
    }
}
