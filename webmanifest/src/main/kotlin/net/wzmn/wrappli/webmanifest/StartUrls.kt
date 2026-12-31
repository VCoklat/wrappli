package net.wzmn.wrappli.webmanifest

/**
 * The address an app starts on, as the site gives it (its manifest, or where its page landed), without what only counts
 * visits: a site's manifest often adds `?utm_source=homescreen` to its start. On the site's main page every parameter goes
 * (the main page does not need them); elsewhere only the known tracking ones, since a page may need the rest. Not used on
 * an address the user typed.
 */
object StartUrls {
    private val TRACKING = setOf(
        "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid", "ttclid", "igshid",
        "mc_cid", "mc_eid", "_ga", "_gl", "li_fat_id", "ref_src", "s_cid",
    )

    fun isTracking(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("utm_") || n in TRACKING
    }

    /** Names of parameters that say an address is signed or let someone in: nothing may be taken from it. */
    private val SIGNED = Regex("sig|token|hash|hmac|code|key|expires|auth|ticket|otp", RegexOption.IGNORE_CASE)
    /** Only counts who passed a link on, on these sites. */
    private val SHARED = mapOf("igsh" to "instagram.com", "si" to "youtube.com|youtu.be|spotify.com", "share_id" to "reddit.com")

    /**
     * A link that comes from another app, or is passed on: without what follows people from one site to the next. All else
     * stays as it is, letter by letter; so does an address that is signed. The same page then has the same address, and is
     * fetched once.
     */
    fun withoutTracking(url: String): String {
        val q = url.indexOf('?')
        if (q < 0 || !url.startsWith("http")) return url
        val hash = url.indexOf('#', q).let { if (it < 0) url.length else it }
        val all = url.substring(q + 1, hash).split('&')
        val host = url.substringAfter("://").takeWhile { it !in "/?#:" }.lowercase()
        val kept = all.filterNot { p ->
            val name = p.substringBefore('=')
            isTracking(name) || SHARED[name.lowercase()]?.split('|')?.any { host == it || host.endsWith(".$it") } == true
        }
        if (kept.size == all.size || kept.any { SIGNED.containsMatchIn(it.substringBefore('=')) }) return url
        return url.substring(0, q) + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + url.substring(hash)
    }

    fun clean(url: String): String {
        val q = url.indexOf('?')
        if (q < 0) return url
        val hash = url.indexOf('#', q).let { if (it < 0) url.length else it }
        val before = url.substring(0, q)
        val fragment = url.substring(hash)
        val path = Urls.path(before) ?: return url
        val kept = if (path == "/") emptyList() else url.substring(q + 1, hash).split('&')
            .filter { it.isNotEmpty() && !isTracking(it.substringBefore('=')) }
        return before + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + fragment
    }
}
