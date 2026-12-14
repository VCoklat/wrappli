package net.wzmn.wrappli.webmanifest

import java.net.URI

/**
 * Other addresses an app opens as its own: a host (`cal.example.com`) or every host under a
 * domain (`*.example.com`, which also takes `example.com` itself). From the site's manifest
 * (`scope_extensions`, each host confirmed by its `/.well-known/web-app-origin-association`) or
 * added by the user. Android's link filter takes the same form (`android:host="*.example.com"`).
 */
object HostPatterns {
    /** At most this many from the manifest, and this many added by the user. */
    const val MAX = 8

    private val LABEL = Regex("[a-z0-9]([a-z0-9-]*[a-z0-9])?")

    /**
     * A pattern as typed or written by a site: lower case, without scheme, path or port. Null
     * when it is not a host, an IP address, or a wildcard over a whole top-level domain (`*.com`).
     */
    fun normalize(input: String): String? {
        var s = input.trim().lowercase()
        s = s.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').trimEnd('.')
        if (':' in s) s = s.substringBefore(':')
        val wild = s.startsWith("*.")
        val host = if (wild) s.removePrefix("*.") else s
        val labels = host.split('.')
        if (labels.size < 2 || labels.any { it.length > 63 || !LABEL.matches(it) }) return null
        if (labels.all { l -> l.all { it.isDigit() } }) return null
        if (labels.last().all { it.isDigit() }) return null
        return if (wild) "*.$host" else host
    }

    /** True when [host] is [pattern]'s host, or under its domain for `*.`. */
    fun matches(pattern: String, host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        if (!pattern.startsWith("*.")) return h == pattern
        val domain = pattern.removePrefix("*.")
        return h == domain || h.endsWith(".$domain")
    }

    fun any(patterns: List<String>, host: String?) = patterns.any { matches(it, host) }

    /**
     * Manifest `scope_extensions`: an object with type "origin" and an origin such as https + `*.example.com`, or a
     * plain origin string (the first draft). https only, no port.
     */
    fun fromManifest(v: Any?): List<String> =
        (v as? List<*>).orEmpty().mapNotNull { e ->
            val origin = when (e) {
                is String -> e
                is Map<*, *> -> (e["origin"] as? String)?.takeIf { (e["type"] as? String ?: "origin") == "origin" }
                else -> null
            } ?: return@mapNotNull null
            val t = origin.trim()
            if (!t.lowercase().startsWith("https://")) return@mapNotNull null
            val rest = t.substring(8).trimEnd('/')
            if ('/' in rest || ':' in rest) return@mapNotNull null
            normalize(rest)
        }.distinct().take(MAX)

    /**
     * True when a host's `/.well-known/web-app-origin-association` names the app: a key that is
     * the app's manifest id (its start address's origin when the manifest has no id), with or
     * without the trailing slash. Anything unreadable says no.
     */
    fun associationNames(json: String, appOrigin: String): Boolean = try {
        val m = Json.parseObject(json)
        val want = Urls.origin(appOrigin)
        m.keys.any { k -> runCatching { Urls.origin(URI(k.trim()).toString()) }.getOrNull() == want }
    } catch (_: Exception) {
        false
    }

    fun associationUrl(host: String) = "https://$host/.well-known/web-app-origin-association"
}
