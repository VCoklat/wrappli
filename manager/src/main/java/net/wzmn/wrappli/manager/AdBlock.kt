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
        val langs = ApiCompat.systemLanguages()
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
    private fun rawDir(ctx: Context) = File(dir(ctx), "raw")
    fun domainsFile(ctx: Context) = File(dir(ctx), "domains.bin")
    fun rulesFile(ctx: Context) = File(dir(ctx), "rules.bin")
    fun filtersFile(ctx: Context) = File(dir(ctx), "filters.txt")
    private fun catalogFile(ctx: Context) = File(dir(ctx), "catalog.json")

    /** Bump when [AdRulesBuilder] output gains capabilities (e.g. `$important` trailer) so all-304 still rebuilds once. */
    private const val BUILDER_VERSION = 2
    private const val KEY_NEEDS_REBUILD = "needsRebuild"

    private enum class FetchStatus { CHANGED, UNCHANGED }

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
        val any = domainsFile(ctx).isFile || rulesFile(ctx).isFile || filtersFile(ctx).isFile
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
        if (!isOn(app) || seedTime(app) <= p.getLong("updatedAt", 0) || p.getBoolean("own", false)) { goOn(app); return }
        Thread {
            runCatching { useSeed(app) }.onFailure { android.util.Log.w("Wrappli", "ad lists of the package: $it") }
            goOn(app)
        }.start()
    }

    /** When the lists that came along in Wrappli's package were made (scripts/seed-lists.sh); 0: there are none. */
    private fun seedTime(ctx: Context): Long = seed(ctx)?.get(0) ?: 0

    /** Their time, and how many hosts and rules they have. */
    private fun seed(ctx: Context): List<Long>? = runCatching {
        ctx.assets.open("adblock/seed.txt").use { it.readBytes().toString(Charsets.UTF_8) }.trim().split(' ').map(String::toLong).takeIf { it.size == 3 }
    }.getOrNull()

    /**
     * The lists of the package, where they are newer than what there is: ads are refused from the first start on, also
     * without a network, and an update of Wrappli saves the download of newer ones.
     */
    private fun useSeed(ctx: Context) {
        val (time, hosts, rules) = seed(ctx) ?: return
        if (_state.value.busy != null) return
        val first = version(ctx) == 0L
        dir(ctx).mkdirs()
        val files = listOf("domains.bin" to domainsFile(ctx), "rules.bin" to rulesFile(ctx)).map { (name, to) ->
            val tmp = File(dir(ctx), "$name.seed")
            // (packed with xz: a third less in the package than Android's own zip makes of them)
            org.tukaani.xz.XZInputStream(ctx.assets.open("adblock/$name.xz").buffered(64 * 1024)).use { i -> tmp.outputStream().use { i.copyTo(it, 64 * 1024) } }
            tmp to to
        }
        check(files.all { (tmp, to) -> tmp.renameTo(to) }) { ctx.getString(R.string.core_ab_cannot_save) }
        prefs(ctx).edit().putLong("updatedAt", time).putLong("checkedAt", time).putInt("rulesBuilderVersion", BUILDER_VERSION)
            .putInt("domains", hosts.toInt()).putInt("rules", rules.toInt()).putBoolean("stale", false).putBoolean("automaticBuilt", true).apply()
        load(ctx)
        if (first) tellApps(ctx)
    }

    /** There are lists, looked after in the last three days. */
    fun isFresh(ctx: Context): Boolean = version(ctx) != 0L && !waiting(ctx) &&
        prefs(ctx).run { System.currentTimeMillis() - maxOf(getLong("checkedAt", 0), getLong("updatedAt", 0)) } in 0 until 3 * 24 * 60 * 60 * 1000L

    private fun goOn(app: Context) {
        val p = prefs(app)
        // Or the lists are weeks old (a phone that is never on Wi-Fi), or the builder format upgraded.
        val lastCheck = maxOf(p.getLong("checkedAt", 0), p.getLong("updatedAt", 0))
        val needsUpgrade = version(app) != 0L && p.getInt("rulesBuilderVersion", 0) < BUILDER_VERSION
        if (waiting(app) || (isOn(app) && (System.currentTimeMillis() - lastCheck > 4 * AdLists.WEEK_MS || needsUpgrade))) update(app)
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

    private fun rawKey(url: String): String =
        java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun rawFile(ctx: Context, url: String) = File(rawDir(ctx), "${rawKey(url)}.gz")

    /**
     * Fetches [url] into a compressed local cache using `ETag` / `Last-Modified` when a cached copy exists.
     * Validators are saved only after the body finishes downloading and is atomically moved into place.
     */
    private fun fetchCached(ctx: Context, url: String, from: String = url): FetchStatus {
        val p = prefs(ctx)
        val k = rawKey(url)
        val cached = rawFile(ctx, url)
        val hasCached = cached.isFile && cached.length() > 0L
        val c = URL(from).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        if (hasCached) {
            p.getString("etag_$k", null)?.let { c.setRequestProperty("If-None-Match", it) }
            p.getString("lastmod_$k", null)?.let { c.setRequestProperty("If-Modified-Since", it) }
        }
        val code = c.responseCode
        if (code == 304 && hasCached) {
            c.disconnect()
            return FetchStatus.UNCHANGED
        }
        if (code != 200) {
            c.disconnect()
            error(ctx.getString(R.string.core_ab_answered, URL(from).host, code))
        }
        val etag = c.getHeaderField("ETag")?.takeIf { it.isNotBlank() }
        val lastMod = c.getHeaderField("Last-Modified")?.takeIf { it.isNotBlank() }
        val expected = if (c.contentEncoding == null) c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L else -1L
        val folder = rawDir(ctx).apply { mkdirs() }
        val tmp = File.createTempFile("$k.", ".gz.tmp", folder)
        try {
            c.inputStream.use { input ->
                // Fast over small: a copy read once for each build.
                object : java.util.zip.GZIPOutputStream(tmp.outputStream().buffered(32 * 1024)) {
                    init { def.setLevel(java.util.zip.Deflater.BEST_SPEED) }
                }.use { gz ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) { gz.write(buf, 0, n); total += n }
                    }
                    if (expected >= 0L && total != expected) {
                        error(ctx.getString(R.string.core_ab_answered, URL(from).host, code))
                    }
                }
            }
            p.edit().putBoolean(KEY_NEEDS_REBUILD, true).commit()
            check(tmp.renameTo(cached)) { ctx.getString(R.string.core_ab_cannot_save) }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        } finally {
            c.disconnect()
        }
        p.edit().apply {
            if (etag != null) putString("etag_$k", etag) else remove("etag_$k")
            if (lastMod != null) putString("lastmod_$k", lastMod) else remove("lastmod_$k")
        }.apply()
        return FetchStatus.CHANGED
    }

    private inline fun readRawLines(ctx: Context, url: String, block: (Sequence<String>) -> Unit) {
        java.util.zip.GZIPInputStream(rawFile(ctx, url).inputStream().buffered(32 * 1024))
            .bufferedReader(Charsets.UTF_8)
            .useLines(block)
    }

    /** Downloads all [targets] (name to url) in parallel (up to 4 workers), returning one Result per URL. */
    private fun downloadAll(ctx: Context, targets: List<Pair<String, String>>): Map<String, Result<FetchStatus>> {
        val unique = targets.distinctBy { it.second }
        if (unique.isEmpty()) return emptyMap()
        rawDir(ctx).listFiles()?.forEach { if (it.name.endsWith(".tmp")) it.delete() }
        val doneCount = java.util.concurrent.atomic.AtomicInteger(0)
        val total = unique.size
        val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(4, total))
        return try {
            val futures = unique.map { (name, url) ->
                url to pool.submit(java.util.concurrent.Callable {
                    val idx = doneCount.incrementAndGet()
                    busy(ctx.getString(R.string.core_ab_downloading, idx, total, name))
                    val got = runCatching { fetchCached(ctx, url) }
                    // The same list from another place, when its first one does not have it.
                    if (got.isFailure && url == AdLists.HOSTS.url) {
                        AdLists.HOSTS_ELSEWHERE.firstNotNullOfOrNull { from -> runCatching { fetchCached(ctx, url, from) }.takeIf { it.isSuccess } } ?: got
                    } else got
                })
            }
            futures.associate { (url, f) -> url to runCatching { f.get() }.fold(onSuccess = { it }, onFailure = { Result.failure(it) }) }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Of [names] (cached files and saved validators), those of no list in [keys] ([rawKey] of each list in use).
     */
    internal fun unused(names: Collection<String>, keys: Set<String>): List<String> = names.filter { name ->
        val key = when {
            name.startsWith("etag_") -> name.removePrefix("etag_")
            name.startsWith("lastmod_") -> name.removePrefix("lastmod_")
            name.endsWith(".gz") -> name.removeSuffix(".gz")
            else -> return@filter false
        }
        key !in keys
    }

    /** Forgets the downloads of lists that are no longer used. */
    private fun prune(ctx: Context, urls: List<String>) {
        val keys = urls.mapTo(HashSet(), ::rawKey)
        val folder = rawDir(ctx)
        unused(folder.list()?.asList().orEmpty(), keys).forEach { File(folder, it).delete() }
        val p = prefs(ctx)
        val gone = unused(p.all.keys, keys)
        if (gone.isNotEmpty()) p.edit().apply { gone.forEach(::remove) }.apply()
    }

    private fun canSkipRebuild(ctx: Context, automatic: Boolean, results: Map<String, Result<FetchStatus>>): Boolean {
        val p = prefs(ctx)
        if (results.isEmpty() || results.values.any { it.getOrNull() != FetchStatus.UNCHANGED }) return false
        if (p.getBoolean(KEY_NEEDS_REBUILD, false)) return false
        if (p.getInt("rulesBuilderVersion", 0) != BUILDER_VERSION) return false
        if (p.getBoolean("stale", false)) return false
        if (p.getBoolean("automaticBuilt", false) != automatic) return false
        return domainsFile(ctx).isFile && rulesFile(ctx).isFile && filtersFile(ctx).isFile
    }

    /**
     * [AdLists]: the hosts first, so that rules for hosts that are refused anyway need not be kept. Line by line; the
     * lists are never whole in memory.
     */
    private fun buildAutomatic(ctx: Context) {
        dir(ctx).mkdirs()
        val sources = listOf(AdLists.HOSTS) + AdLists.RULES
        val results = downloadAll(ctx, sources.map { it.name to it.url })
        if (canSkipRebuild(ctx, automatic = true, results)) {
            prefs(ctx).edit().putLong("checkedAt", System.currentTimeMillis()).apply()
            return
        }
        val failed = sources.filter { results[it.url]?.isFailure == true }.map { it.name }
        // What there is now is better than half of something newer.
        if (failed.isNotEmpty() && rulesFile(ctx).isFile && prefs(ctx).getBoolean("automaticBuilt", false)) {
            error(ctx.getString(R.string.core_ab_could_not_download, failed.joinToString()))
        }
        busy(ctx.getString(R.string.core_ab_preparing))
        val hosts = DomainSet.Builder()
        if (results[AdLists.HOSTS.url]?.isSuccess == true && rawFile(ctx, AdLists.HOSTS.url).isFile) {
            runCatching { readRawLines(ctx, AdLists.HOSTS.url) { lines -> lines.forEach { hosts.addLine(it, "wildcard") } } }
        }
        val tmpD = File(dir(ctx), "domains.tmp")
        val unique = tmpD.outputStream().use { hosts.write(it) }
        val known = if (unique > 0 && tmpD.length() > 0L) {
            java.io.FileInputStream(tmpD).channel.use { ch ->
                DomainSet.read(ch.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, ch.size()))
            }
        } else null
        val rules = AdRulesBuilder { known?.contains(it) == true }
        val tmpF = File(dir(ctx), "filters.tmp")
        tmpF.bufferedWriter().use { old ->
            for (list in AdLists.RULES) {
                if (results[list.url]?.isSuccess == true && rawFile(ctx, list.url).isFile) {
                    runCatching {
                        readRawLines(ctx, list.url) { lines ->
                            lines.forEach { line ->
                                rules.add(line)
                                if (list.old) old.append(line).append('\n')
                            }
                        }
                    }
                }
                rules.endOfList()
            }
        }
        check(unique > 0 || rules.size > 0) {
            tmpD.delete(); tmpF.delete()
            ctx.getString(R.string.core_ab_could_not_download, failed.joinToString())
        }
        prefs(ctx).edit().putBoolean("automaticBuilt", true).apply()
        finish(ctx, tmpD, unique, rules, tmpF, failed, sources.map { it.url })
    }

    /** Puts the finished files in place of the ones before. */
    private fun finish(ctx: Context, hosts: File, unique: Int, rules: AdRulesBuilder, old: File, failed: List<String>, urls: List<String>) {
        val tmpR = File(dir(ctx), "rules.tmp")
        tmpR.outputStream().use { rules.write(it) }
        check(hosts.renameTo(domainsFile(ctx)) && tmpR.renameTo(rulesFile(ctx)) && old.renameTo(filtersFile(ctx))) { ctx.getString(R.string.core_ab_cannot_save) }
        val now = System.currentTimeMillis()
        prefs(ctx).edit()
            .putLong("updatedAt", now)
            .putLong("checkedAt", now)
            .putInt("rulesBuilderVersion", BUILDER_VERSION)
            .putInt("domains", unique)
            .putInt("rules", rules.size)
            .putBoolean("stale", false)
            .putBoolean(KEY_NEEDS_REBUILD, failed.isNotEmpty())
            .apply()
        // Only once all of the new ones are here: until then the old downloads may be needed again.
        if (failed.isEmpty()) prune(ctx, urls)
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
        dir(ctx).mkdirs()
        val files = chosen.flatMap { e -> e.files.map { e to it } }
        val pageRules = pageRuleLists()
        val targets = files.map { (e, file) -> e.name to file.second } + pageRules.map { "EasyList" to it }
        val results = downloadAll(ctx, targets)
        if (canSkipRebuild(ctx, automatic = false, results)) {
            p.edit().putLong("checkedAt", System.currentTimeMillis()).apply()
            return
        }
        val failed = ArrayList<String>()
        for ((e, file) in files) if (results[file.second]?.isFailure == true) failed += e.name
        for (url in pageRules) if (results[url]?.isFailure == true) failed += "EasyList"
        busy(ctx.getString(R.string.core_ab_preparing))
        val domains = DomainSet.Builder()
        val rules = AdRulesBuilder()
        val tmpF = File(dir(ctx), "filters.tmp")
        tmpF.bufferedWriter().use { filters ->
            for ((_, file) in files) {
                val (format, url) = file
                if (results[url]?.isSuccess == true && rawFile(ctx, url).isFile) {
                    runCatching {
                        readRawLines(ctx, url) { lines ->
                            if (format == "abp") lines.forEach { line ->
                                // Whole-domain rules go with the domains; the rest (paths, page rules) to the filters.
                                if (!domains.addLine(line, "abp")) { rules.add(line); filters.append(line).append('\n') }
                            } else lines.forEach { domains.addLine(it, format) }
                        }
                    }
                }
                rules.endOfList()
            }
            for (url in pageRules) {
                if (results[url]?.isSuccess == true && rawFile(ctx, url).isFile) {
                    runCatching {
                        readRawLines(ctx, url) { lines -> lines.forEach { rules.add(it); filters.append(it).append('\n') } }
                    }
                }
                rules.endOfList()
            }
        }
        check(domains.count > 0 || rules.size > 0) {
            tmpF.delete()
            if (failed.isNotEmpty()) ctx.getString(R.string.core_ab_could_not_download, failed.joinToString()) else ctx.getString(R.string.core_ab_no_list)
        }
        val tmpD = File(dir(ctx), "domains.tmp")
        val unique = tmpD.outputStream().use { domains.write(it) }
        p.edit().putBoolean("automaticBuilt", false).apply()
        finish(ctx, tmpD, unique, rules, tmpF, failed, targets.map { it.second })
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
