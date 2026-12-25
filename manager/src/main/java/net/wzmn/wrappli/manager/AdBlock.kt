package net.wzmn.wrappli.manager

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.wzmn.wrappli.webmanifest.AdRulesBuilder
import net.wzmn.wrappli.webmanifest.DomainSet
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ad and tracker blocking for all apps: on from the start, with lists nobody has to choose ([AdLists]).
 *
 * Who would rather choose gets the lists RethinkDNS offers: its public catalog (serverless-dns/blocklists on
 * GitHub, MPL-2.0) names each list and where its authors publish it, and Wrappli downloads the
 * chosen ones from there. Starts with the catalog's "recommended" lists, as RethinkDNS does, plus
 * Fanboy's Annoyance List (pop-ups and overlays, which the recommended lists leave; a user's report).
 * Besides, EasyList's page rules always come along (and its list for the phone's language), which a DNS
 * blocker cannot use: they hide the empty boxes ads leave.
 *
 * The lists are downloaded at once when there are none yet, and then weekly on Wi-Fi ([AdLists.schedule]).
 * They are worked through once, here; the apps get the result from [ShellLinkProvider] when they start and only map
 * it: `domains.bin` ([DomainSet]) and `rules.bin` ([net.wzmn.wrappli.webmanifest.AdRules]). `filters.txt` is for
 * apps with an older template ([net.wzmn.wrappli.webmanifest.AdFilters]).
 */
object AdBlock {
    const val CATALOG_URL = "https://raw.githubusercontent.com/serverless-dns/blocklists/main/config.json"
    const val CATALOG_PAGE = "https://github.com/serverless-dns/blocklists"

    private const val EASYLIST = "https://easylist.to/easylist/easylist.txt"
    /** AdGuard's "Mobile App Banners" (GPL-3.0): the sites' own "get our app" banners and sheets, in uBlock's syntax. */
    private const val APP_BANNERS = "https://filters.adtidy.org/extension/ublock/filters/20.txt"

    /** EasyList's lists for one language, by the phone's languages. */
    private val REGIONAL = mapOf(
        "he" to "https://raw.githubusercontent.com/easylist/EasyListHebrew/master/EasyListHebrew.txt",
        "iw" to "https://raw.githubusercontent.com/easylist/EasyListHebrew/master/EasyListHebrew.txt",
        "de" to "https://easylist.to/easylistgermany/easylistgermany.txt",
        "it" to "https://easylist-downloads.adblockplus.org/easylistitaly.txt",
        "nl" to "https://easylist-downloads.adblockplus.org/easylistdutch.txt",
        "zh" to "https://easylist-downloads.adblockplus.org/easylistchina.txt",
        "in" to "https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt",
        "id" to "https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt",
    )

    private fun pageRuleLists(): List<String> {
        val langs = android.os.LocaleList.getDefault().let { l -> (0 until l.size()).map { l[it].language } }
        return (listOf(EASYLIST, APP_BANNERS) + langs.mapNotNull { REGIONAL[it] }).distinct()
    }

    /** Lists chosen from the start besides the catalog's "recommended" ones, by their catalog name. */
    private val EXTRA_DEFAULTS = setOf("Fanboy's Annoyance List")

    /** The lists used until the user chooses: RethinkDNS's recommendation and [EXTRA_DEFAULTS]. */
    fun defaults(catalog: List<Entry>): Set<String> =
        catalog.filter { "recommended" in it.packs || it.name in EXTRA_DEFAULTS }.map { it.name }.toSet()

    /** One list of the catalog (some have more than one file). */
    class Entry(val name: String, val group: String, val project: String, val files: List<Pair<String, String>>, val packs: List<String>, val levels: List<Int>) {
        fun level(pack: String): Int? = packs.indexOf(pack).takeIf { it >= 0 }?.let { levels.getOrNull(it) ?: 0 }
    }

    class State(
        val enabled: Boolean = true,
        val pageRules: Boolean = true,
        val chosen: Set<String> = emptySet(),
        val updatedAt: Long = 0,
        val domains: Int = 0,
        val rules: Int = 0,
        val busy: String? = null,
        val error: String? = null,
        val catalog: List<Entry> = emptyList(),
        /** The chosen lists changed since the last download. */
        val stale: Boolean = false,
        /** [AdLists] are used; false: the user's own choice ([chosen]). */
        val automatic: Boolean = true,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> get() = _state

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("adblock", Context.MODE_PRIVATE)
    private fun dir(ctx: Context) = File(ctx.filesDir, "adblock")
    fun domainsFile(ctx: Context) = File(dir(ctx), "domains.bin")
    fun rulesFile(ctx: Context) = File(dir(ctx), "rules.bin")
    fun filtersFile(ctx: Context) = File(dir(ctx), "filters.txt")
    private fun catalogFile(ctx: Context) = File(dir(ctx), "catalog.json")

    fun load(ctx: Context) {
        val p = prefs(ctx)
        val catalog = _state.value.catalog.ifEmpty { runCatching { parseCatalog(catalogFile(ctx).readText()) }.getOrDefault(emptyList()) }
        _state.value = _state.value.let { s ->
            State(
                enabled = p.getBoolean("enabled", true),
                pageRules = p.getBoolean("pageRules", true),
                chosen = p.getStringSet("chosen", null) ?: emptySet(),
                updatedAt = p.getLong("updatedAt", 0),
                domains = p.getInt("domains", 0),
                rules = p.getInt("rules", 0),
                busy = s.busy, error = s.error, catalog = catalog,
                stale = p.getBoolean("stale", false),
                automatic = !p.getBoolean("own", false),
            )
        }
    }

    /** What the apps get: 0 = off (or nothing downloaded yet). */
    fun version(ctx: Context): Long {
        val p = prefs(ctx)
        val any = domainsFile(ctx).isFile || filtersFile(ctx).isFile
        return if (p.getBoolean("enabled", true) && any) p.getLong("updatedAt", 0) else 0
    }

    fun isOn(ctx: Context) = prefs(ctx).getBoolean("enabled", true)

    /**
     * Wrappli started or was updated: ad blocking goes on by itself. The first time with this version it is turned on
     * for every app, with the lists nobody has to choose (it used to be off, and the apps' switches with it); after
     * that everything stays as the user sets it.
     */
    fun begin(ctx: Context) {
        val app = ctx.applicationContext
        val p = prefs(app)
        if (!p.getBoolean("begun", false)) {
            p.edit().putBoolean("enabled", true).putBoolean("own", false).putBoolean("begun", true).apply()
            for (r in AppStore.all(app)) if (r.blockAds != true) AppStore.save(app, r.copy(blockAds = true))
        }
        // Or the lists are weeks old (a phone that is never on Wi-Fi).
        if (waiting(app) || (isOn(app) && System.currentTimeMillis() - p.getLong("updatedAt", 0) > 4 * AdLists.WEEK_MS)) update(app)
        AdLists.schedule(app)
    }

    /** On, and the first lists are still to be downloaded. */
    fun waiting(ctx: Context): Boolean = isOn(ctx) && (version(ctx) == 0L || prefs(ctx).run { !getBoolean("own", false) && !getBoolean("automaticBuilt", false) })

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("enabled", on).apply()
        load(ctx)
        AdLists.schedule(ctx)
        if (waiting(ctx)) update(ctx) else tellApps(ctx)
    }

    /**
     * Tells the installed apps that ad blocking changed (turned on or off, new lists), so an app
     * open meanwhile picks it up at once rather than on its next return to the front.
     */
    private fun tellApps(ctx: Context) {
        val app = ctx.applicationContext
        Thread {
            for (r in runCatching { AppStore.all(app) }.getOrDefault(emptyList())) runCatching {
                app.sendBroadcast(android.content.Intent(SiteReports.ACTION_CONFIG).setClassName(r.packageName, SiteReports.READ_SITE_RECEIVER))
            }
        }.start()
    }

    fun setChosen(ctx: Context, names: Set<String>) {
        prefs(ctx).edit().putStringSet("chosen", names).putBoolean("own", true).putBoolean("automaticBuilt", false).putBoolean("stale", true).apply()
        load(ctx)
    }

    /** Back to the lists nobody has to choose. */
    fun setAutomatic(ctx: Context) {
        prefs(ctx).edit().putBoolean("own", false).putBoolean("stale", true).apply()
        load(ctx)
    }

    /** Downloads RethinkDNS's catalog (for the list choice), on a worker thread. */
    fun fetchCatalog(ctx: Context) {
        val app = ctx.applicationContext
        if (_state.value.busy != null) return
        busy(app.getString(R.string.core_ab_getting_lists))
        Thread {
            val error = runCatching {
                val text = get(app, CATALOG_URL).use { it.readBytes().toString(Charsets.UTF_8) }
                val list = parseCatalog(text)
                check(list.size > 10) { app.getString(R.string.core_ab_catalog_empty) }
                dir(app).mkdirs()
                catalogFile(app).writeText(text)
                _state.value = State(catalog = list)
            }.exceptionOrNull()?.let { describe(app, it) }
            done(app, error, tell = false)
        }.start()
    }

    /** Downloads the lists again and builds what the apps use, on a worker thread; [then] false when nothing came of it. */
    fun update(ctx: Context, then: (Boolean) -> Unit = {}) {
        val app = ctx.applicationContext
        if (_state.value.busy != null) { then(true); return }
        load(app)
        busy(app.getString(R.string.core_ab_starting))
        Thread {
            val first = version(app) == 0L
            val e = runCatching { if (_state.value.automatic) buildAutomatic(app) else build(app) }.exceptionOrNull()
            // Newer lists: each app takes them when it is opened next, without being woken for them.
            done(app, e?.let { describe(app, it) }, tell = first)
            AdLists.schedule(app)
            then(e == null || e is Partial)
        }.start()
    }

    /**
     * [AdLists]: the hosts first, so that rules for hosts that are refused anyway need not be kept. Line by line; the
     * lists are never whole in memory.
     */
    private fun buildAutomatic(ctx: Context) {
        dir(ctx).mkdirs()
        val failed = ArrayList<String>()
        val steps = AdLists.RULES.size + 1
        fun step(n: Int, name: String) = busy(ctx.getString(R.string.core_ab_downloading, n, steps, name))
        step(1, AdLists.HOSTS.name)
        val hosts = DomainSet.Builder()
        runCatching { get(ctx, AdLists.HOSTS.url).bufferedReader().useLines { lines -> lines.forEach { hosts.addLine(it, "wildcard") } } }
            .onFailure { failed += AdLists.HOSTS.name }
        val tmpD = File(dir(ctx), "domains.tmp")
        val unique = tmpD.outputStream().use { hosts.write(it) }
        val known = DomainSet.read(java.nio.ByteBuffer.wrap(tmpD.readBytes()))
        val rules = AdRulesBuilder { known?.contains(it) == true }
        val tmpF = File(dir(ctx), "filters.tmp")
        tmpF.bufferedWriter().use { old ->
            AdLists.RULES.forEachIndexed { i, list ->
                step(i + 2, list.name)
                runCatching {
                    get(ctx, list.url).bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            rules.add(line)
                            if (list.old) old.append(line).append('\n')
                        }
                    }
                }.onFailure { failed += list.name }
                rules.endOfList()
            }
        }
        busy(ctx.getString(R.string.core_ab_preparing))
        // What there is now is better than half of something newer.
        if (failed.isNotEmpty() && rulesFile(ctx).isFile && prefs(ctx).getBoolean("automaticBuilt", false)) {
            tmpD.delete()
            tmpF.delete()
            error(ctx.getString(R.string.core_ab_could_not_download, failed.joinToString()))
        }
        check(unique > 0 || rules.size > 0) { ctx.getString(R.string.core_ab_could_not_download, failed.joinToString()) }
        prefs(ctx).edit().putBoolean("automaticBuilt", true).apply()
        finish(ctx, tmpD, unique, rules, tmpF, failed)
    }

    /** Puts the finished files in place of the ones before. */
    private fun finish(ctx: Context, hosts: File, unique: Int, rules: AdRulesBuilder, old: File, failed: List<String>) {
        val tmpR = File(dir(ctx), "rules.tmp")
        tmpR.outputStream().use { rules.write(it) }
        check(hosts.renameTo(domainsFile(ctx)) && tmpR.renameTo(rulesFile(ctx)) && old.renameTo(filtersFile(ctx))) { ctx.getString(R.string.core_ab_cannot_save) }
        prefs(ctx).edit().putLong("updatedAt", System.currentTimeMillis()).putInt("domains", unique).putInt("rules", rules.size).putBoolean("stale", false).apply()
        if (failed.isNotEmpty()) throw Partial(ctx.getString(R.string.core_ab_partial, failed.distinct().joinToString()))
    }

    private fun build(ctx: Context) {
        val p = prefs(ctx)
        var catalog = _state.value.catalog
        if (catalog.isEmpty()) {
            busy(ctx.getString(R.string.core_ab_getting_lists))
            val text = get(ctx, CATALOG_URL).use { it.readBytes().toString(Charsets.UTF_8) }
            catalog = parseCatalog(text)
            dir(ctx).mkdirs()
            catalogFile(ctx).writeText(text)
        }
        // First time: the default lists.
        val chosenNames = p.getStringSet("chosen", null) ?: defaults(catalog).also {
            p.edit().putStringSet("chosen", it).apply()
        }
        val chosen = catalog.filter { it.name in chosenNames }
        val domains = DomainSet.Builder()
        val rules = AdRulesBuilder()
        dir(ctx).mkdirs()
        val tmpF = File(dir(ctx), "filters.tmp")
        val filters = tmpF.bufferedWriter()
        val failed = ArrayList<String>()
        val files = chosen.flatMap { e -> e.files.map { e to it } }
        files.forEachIndexed { i, (e, file) ->
            busy(ctx.getString(R.string.core_ab_downloading, i + 1, files.size, e.name))
            val (format, url) = file
            runCatching {
                get(ctx, url).bufferedReader().useLines { lines ->
                    if (format == "abp") lines.forEach { line ->
                        // Whole-domain rules go with the domains; the rest (paths, page rules) to the filters.
                        if (!domains.addLine(line, "abp")) { rules.add(line); filters.append(line).append('\n') }
                    } else lines.forEach { domains.addLine(it, format) }
                }
            }.onFailure { failed += e.name }
            rules.endOfList()
        }
        val pageRules = pageRuleLists()
        pageRules.forEachIndexed { i, url ->
            busy(ctx.getString(R.string.core_ab_downloading_rules, i + 1, pageRules.size))
            runCatching {
                get(ctx, url).bufferedReader().useLines { lines -> lines.forEach { rules.add(it); filters.append(it).append('\n') } }
            }.onFailure { failed += "EasyList" }
            rules.endOfList()
        }
        filters.close()
        busy(ctx.getString(R.string.core_ab_preparing))
        check(domains.count > 0 || rules.size > 0) { if (failed.isNotEmpty()) ctx.getString(R.string.core_ab_could_not_download, failed.joinToString()) else ctx.getString(R.string.core_ab_no_list) }
        val tmpD = File(dir(ctx), "domains.tmp")
        val unique = tmpD.outputStream().use { domains.write(it) }
        finish(ctx, tmpD, unique, rules, tmpF, failed)
    }

    private class Partial(message: String) : Exception(message)

    private fun busy(text: String) { _state.value = _state.value.let { State(it.enabled, it.pageRules, it.chosen, it.updatedAt, it.domains, it.rules, text, null, it.catalog, it.stale, it.automatic) } }

    private fun done(ctx: Context, error: String?, tell: Boolean = true) {
        _state.value = _state.value.let { State(catalog = it.catalog) }
        load(ctx)
        _state.value = _state.value.let { State(it.enabled, it.pageRules, it.chosen, it.updatedAt, it.domains, it.rules, null, error, it.catalog, it.stale, it.automatic) }
        if (tell) tellApps(ctx)
    }

    private fun describe(ctx: Context, t: Throwable) = when (t) {
        is Partial -> t.message
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException -> ctx.getString(R.string.core_ab_no_connection)
        else -> t.message ?: t.javaClass.simpleName
    }

    private fun get(ctx: Context, url: String): java.io.InputStream {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        if (c.responseCode != 200) { c.disconnect(); error(ctx.getString(R.string.core_ab_answered, URL(url).host, c.responseCode)) }
        return c.inputStream
    }

    fun parseCatalog(text: String): List<Entry> {
        val conf = JSONObject(text).getJSONArray("conf")
        fun strings(v: Any?): List<String> = when (v) { is JSONArray -> (0 until v.length()).map { v.optString(it) }; is String -> listOf(v); else -> emptyList() }
        return (0 until conf.length()).mapNotNull { i ->
            val o = conf.optJSONObject(i) ?: return@mapNotNull null
            val urls = strings(o.opt("url"))
            val formats = strings(o.opt("format"))
            val files = urls.mapIndexedNotNull { k, u -> u.takeIf { it.startsWith("https://") }?.let { (formats.getOrNull(k) ?: formats.firstOrNull() ?: "domains") to it } }
            val packs = strings(o.opt("pack"))
            if (files.isEmpty() || "ignore" in packs || "dead" in packs) return@mapNotNull null
            val levels = o.optJSONArray("level")?.let { a -> (0 until a.length()).map { a.optInt(it) } } ?: emptyList()
            Entry(o.optString("vname").ifBlank { "List ${i + 1}" }, o.optString("group"), o.optString("subg"), files, packs, levels)
        }.distinctBy { it.name }
    }
}
