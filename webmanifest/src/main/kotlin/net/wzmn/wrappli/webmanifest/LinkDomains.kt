package net.wzmn.wrappli.webmanifest

import java.net.URI

/**
 * Other addresses of a site (t.me for Telegram, fb.me for Facebook), found and confirmed the way
 * the site itself declares them, so that the app can open their links too.
 *
 * Candidates are the other hosts its own pages link to. A candidate counts only when its Digital
 * Asset Links file (`/.well-known/assetlinks.json`, where a domain names the Android apps it
 * belongs to) names exactly the same apps as the site's own file, or says outright that it belongs
 * to the site (a web statement naming it). Redirects are never taken as proof (owner, 2026-12-01).
 * Pure JVM: the manager checks when an app is made, the app itself each time it opens.
 */
object LinkDomains {
    /** At most this many candidates are checked at a time (each is one request). */
    const val MAX_CANDIDATES = 20

    /** What one assetlinks.json says: the Android apps, and the web sites it delegates to. */
    data class Statements(val packages: Set<String>, val sites: Set<String>) {
        val isEmpty: Boolean get() = packages.isEmpty() && sites.isEmpty()
    }

    val NONE = Statements(emptySet(), emptySet())

    fun assetLinksUrl(host: String) = "https://$host/.well-known/assetlinks.json"

    /** Parses an assetlinks.json; anything unreadable says nothing. */
    fun parse(json: String): Statements = try {
        val list = Json.parse(json) as? List<*> ?: return NONE
        val packages = mutableSetOf<String>()
        val sites = mutableSetOf<String>()
        for (s in list) {
            val target = (s as? Map<*, *>)?.get("target") as? Map<*, *> ?: continue
            when (target["namespace"]) {
                "android_app" -> (target["package_name"] as? String)?.let { packages += it }
                "web" -> (target["site"] as? String)?.let { hostOf(it) }?.let { sites += it }
            }
        }
        Statements(packages, sites)
    } catch (_: Exception) {
        NONE
    }

    /**
     * The hosts whose file speaks for [siteHost]: itself, then its parent domains down to two labels
     * (web.telegram.org has no file, telegram.org has). The first one with a file is the site's.
     */
    fun siteFileHosts(siteHost: String): List<String> {
        val labels = siteHost.lowercase().removePrefix("www.").split('.')
        val out = mutableListOf(siteHost.lowercase())
        for (i in 1..labels.size - 2) out += labels.drop(i).joinToString(".")
        if (!siteHost.startsWith("www.") && labels.size == 2) out += "www.$siteHost"
        return out.distinct()
    }

    /**
     * Hosts linked from the site's pages that may be other addresses of it: https, not the site's
     * own domain, not an IP address, each once, at most [MAX_CANDIDATES], in page order.
     */
    fun candidates(siteHost: String, links: Iterable<String>, skip: Set<String> = emptySet()): List<String> {
        val own = registrable(siteHost)
        val out = LinkedHashSet<String>()
        for (link in links) {
            val u = runCatching { URI(link.trim()) }.getOrNull() ?: continue
            if (!u.scheme.equals("https", true)) continue
            val h = u.host?.lowercase()?.trimEnd('.') ?: continue
            if (h.none { it == '.' } || h.all { it.isDigit() || it == '.' } || ':' in h) continue
            if (registrable(h) == own || h in skip) continue
            out += h
            if (out.size >= MAX_CANDIDATES) break
        }
        return out.toList()
    }

    /**
     * True when [candidate]'s file confirms it belongs with the site: the same apps exactly (a
     * company's other sites name other apps too, so sharing one is not enough), or a statement
     * that names the site itself.
     */
    fun confirms(siteHost: String, site: Statements, candidate: Statements): Boolean {
        if (candidate.isEmpty) return false
        if (site.packages.isNotEmpty() && candidate.packages == site.packages) return true
        val bare = siteHost.lowercase().removePrefix("www.")
        return candidate.sites.any { it.removePrefix("www.") == bare || bare.endsWith(".${it.removePrefix("www.")}") }
    }

    /**
     * The whole check: [fetch] reads a file (null when there is none). Returns the confirmed hosts
     * among [candidates], in their order.
     *
     * [opensPage] says whether the host's front page (`https://host/`) answers with a page, after
     * any redirect. A site's file server carries the same file (LinkedIn's dms.licdn.com, of its
     * images and files) but has no front page ("not found"), and its links are never pages to
     * open in the app; another address of the site shows a page or sends to the site (t.me →
     * telegram.org, lnkd.in → linkedin.com).
     */
    fun confirmed(siteHost: String, candidates: List<String>, opensPage: (String) -> Boolean = { true }, fetch: (String) -> String?): List<String> {
        if (candidates.isEmpty()) return emptyList()
        val site = siteFileHosts(siteHost).asSequence().map { h -> fetch(assetLinksUrl(h))?.let(::parse) ?: NONE }.firstOrNull { !it.isEmpty } ?: NONE
        return candidates.filter { c -> confirms(siteHost, site, fetch(assetLinksUrl(c))?.let(::parse) ?: NONE) && opensPage(c) }
    }

    /**
     * Addresses in a page's HTML, links (`<a href>`) first, then any other https address in it
     * (a script's own list: Telegram Web names t.me, telegram.me and telegram.dog there).
     */
    fun linksIn(html: String): List<String> {
        val anchors = Regex("""<a\s[^>]*href=["'](https://[^"'\s>]+)""", RegexOption.IGNORE_CASE).findAll(html).map { it.groupValues[1] }
        val any = Regex("""https://[A-Za-z0-9.-]+""").findAll(html).map { it.value }
        return (anchors + any).distinct().take(2000).toList()
    }

    /** The app link a page of such an address declares (App Links: `al:android:url`), e.g. tg://resolve?domain=x. */
    fun declaredAppUrl(html: String): String? =
        Regex("""<meta[^>]+property=["']al:android:url["'][^>]*>""", RegexOption.IGNORE_CASE).find(html)?.value
            ?.let { Regex("""content=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
            ?.replace("&amp;", "&")

    /** Up to [max] bytes of [input] (InputStream.readNBytes is Android 13+ only). */
    fun readAtMost(input: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun hostOf(site: String): String? = runCatching { URI(site).host?.lowercase()?.trimEnd('.') }.getOrNull()

    /** The last two labels, or three for a two-letter country code under a short second level (co.il, co.uk). */
    fun registrable(host: String): String {
        val l = host.lowercase().trimEnd('.').split('.')
        if (l.size <= 2) return l.joinToString(".")
        val second = l[l.size - 2]
        val takeThree = l.last().length == 2 && (second.length <= 3 && second in SECOND_LEVELS)
        return l.takeLast(if (takeThree) 3 else 2).joinToString(".")
    }

    private val SECOND_LEVELS = setOf("co", "com", "net", "org", "ac", "gov", "edu", "or", "ne", "go", "muni")
}
