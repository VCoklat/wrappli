package net.wzmn.wrappli.shell

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.Toast
import androidx.webkit.JavaScriptReplyProxy
import java.io.ByteArrayInputStream
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import net.wzmn.wrappli.webmanifest.AdFilters
import net.wzmn.wrappli.webmanifest.AdRules
import net.wzmn.wrappli.webmanifest.DomainSet

/**
 * Ad blocking, with the filter lists the manager keeps. Ad requests are refused in `shouldInterceptRequest`, ad pages are
 * not opened ([refusesPage]), and ad boxes on the page are hidden ([AdHider]). The user can turn it off for this app in
 * the menu. The manager made one file of the rules ([AdRules]): it is mapped, not read, so starting an app costs nothing
 * for it.
 */
internal object AdBlocker {
    @Volatile private var filters: Lists? = null
    @Volatile private var siteOn = true
    private var started = false
    @Volatile private var loadedVersion = 0L
    /** Set by the open screen: Wrappli said something changed (see [recheck]). */
    var changed: (() -> Unit)? = null
    private var checking = false
    private val waiting = mutableListOf<() -> Unit>()
    /** While the lists are on their way (they take a moment longer when Wrappli has to start first). */
    @Volatile private var loading: CountDownLatch? = null
    @Volatile private var loadingUntil = 0L
    /** Pages that asked what to hide before the lists were there. */
    private val asked = ArrayList<() -> Unit>()
    /** Whether the scripts in each WebView were put there with ad blocking on. */
    private val scripts = WeakHashMap<WebView, Boolean>()

    /** The manager has a list and ad blocking is on there. */
    val available: Boolean get() = filters != null

    /** Ads are blocked in this app (the list is there and the user did not turn it off here). */
    val active: Boolean get() = filters != null && siteOn
    /** What the user chose for this app, whether or not Wrappli blocks ads now. */
    val wanted: Boolean get() = siteOn

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wrappli", Context.MODE_PRIVATE)

    /** What the user chose for this app, before its first page is made. */
    fun choose(ctx: Context, config: ShellConfig) {
        siteOn = config.blockAds ?: prefs(ctx.applicationContext).getBoolean(KEY_SITE_ON, true)
    }

    /** Begins loading the lists early, before the WebView exists (no callback runs here). */
    fun preload(ctx: Context, config: ShellConfig, link: ManagerLink) {
        choose(ctx, config)
        if (filters != null || started) return
        launchLoad(config, link)
    }

    /** Reads the list (once per run); [onReady] runs on the main thread when ad blocking is ready. */
    fun start(ctx: Context, config: ShellConfig, link: ManagerLink, onReady: () -> Unit) {
        choose(ctx, config)
        if (filters != null) { onReady(); return }
        waiting += onReady
        if (started) return
        launchLoad(config, link)
    }

    private fun launchLoad(config: ShellConfig, link: ManagerLink) {
        started = true
        val gate = CountDownLatch(1)
        loadingUntil = SystemClock.uptimeMillis() + WAIT_MS
        loading = gate
        Thread {
            val f = runCatching { load(link, config.startUrl.host) }.onFailure { Log.w(TAG, "ad blocking: cannot load the lists", it) }.getOrNull()
            filters = f
            loading = null
            gate.countDown()
            Handler(Looper.getMainLooper()).post {
                // Off in Wrappli (or unreadable): asked again on the next start.
                if (f == null) started = false
                asked.toList().also { asked.clear() }.forEach { it() }
                if (f != null) waiting.forEach { it() }
                waiting.clear()
            }
        }.start()
    }

    /** The lists; a request that comes just before they are there waits, so that the first page has no ads either. */
    private fun ready(): Lists? {
        filters?.let { return it }
        val gate = loading ?: return filters
        val left = loadingUntil - SystemClock.uptimeMillis()
        if (left > 0) runCatching { gate.await(left, TimeUnit.MILLISECONDS) }
        return filters
    }

    /**
     * On return to the app: ad blocking may have been turned on or off in Wrappli, or its lists
     * updated, while the app was away. [onChange] runs on the main thread when it was turned on or off
     * (the page should load again); newer lists are simply used from now on.
     */
    fun recheck(ctx: Context, config: ShellConfig, link: ManagerLink, onChange: () -> Unit) {
        if (checking || (started && filters == null)) { Log.i(TAG, "ad blocking: recheck skipped (checking $checking, loading ${started && filters == null})"); return }
        checking = true
        val app = ctx.applicationContext
        Thread {
            val answer = runCatching { link.call("adblock") }.getOrNull()
            val version = answer?.getLong("version", 0) ?: 0L
            // Newer lists: read from this same answer. Else only the version is wanted.
            if (answer != null && version != 0L && version != loadedVersion && filters != null)
                runCatching { read(answer, config.startUrl.host) }.onFailure { Log.w(TAG, "ad blocking: cannot load the newer lists", it) }.getOrNull()?.let { filters = it }
            // Closed twice does no harm.
            @Suppress("DEPRECATION")
            for (key in listOf("domains", "rules", "filters")) runCatching { answer?.getParcelable<ParcelFileDescriptor>(key)?.close() }
            Handler(Looper.getMainLooper()).post {
                checking = false
                Log.i(TAG, "ad blocking: Wrappli has version $version (answer ${answer != null}), the app has $loadedVersion, lists ${filters != null}")
                if (answer == null) return@post
                if (version == 0L && filters != null) {
                    filters = null
                    loadedVersion = 0
                    started = false
                    onChange()
                } else if (version != 0L && filters == null) {
                    started = false
                    start(app, config, link, onChange)
                }
            }
        }.start()
    }

    /** Reads the manager's files (through the descriptors it hands over; no copy is kept). */
    private fun load(link: ManagerLink, appHost: String?): Lists? {
        val answer = link.call("adblock") ?: return null
        if (answer.getLong("version", 0) == 0L) return null
        return read(answer, appHost)
    }

    private fun read(answer: android.os.Bundle, appHost: String?): Lists? {
        val t = System.currentTimeMillis()
        @Suppress("DEPRECATION")
        val domains = answer.getParcelable<ParcelFileDescriptor>("domains")?.let { fd ->
            fd.use { java.io.FileInputStream(it.fileDescriptor).channel.use { ch -> DomainSet.read(ch.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, ch.size())) } }
        }
        @Suppress("DEPRECATION")
        val rules = answer.getParcelable<ParcelFileDescriptor>("rules")?.let { fd ->
            fd.use { java.io.FileInputStream(it.fileDescriptor).channel.use { ch -> AdRules.read(ch.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, ch.size())) } }
        }
        // The lists' text, from a Wrappli that does not make that file yet.
        @Suppress("DEPRECATION")
        val filters = answer.getParcelable<ParcelFileDescriptor>("filters")?.let { fd ->
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { if (rules != null) null else AdFilters.parse(it.readBytes().toString(Charsets.UTF_8)) }
        }
        if (domains == null && rules == null && filters == null) return null
        // Only now: lists that could not be read are tried again the next time.
        loadedVersion = answer.getLong("version", 0)
        Log.i(TAG, "ad blocking: ${domains?.size ?: 0} domains, ${rules?.size ?: filters?.size ?: 0} rules, read in ${System.currentTimeMillis() - t} ms")
        return Lists(domains, rules, filters, appHost)
    }

    private class Lists(val domains: DomainSet?, val rules: AdRules?, val filters: AdFilters?, appHost: String?) {
        private val appSite = appHost?.let(AdFilters::registrable)
        /** The app is for a site that a domain list names: that list does not cut it off. */
        private val listed = appHost != null && domains?.contains(appHost) == true

        private fun own(host: String) = appSite != null && (host == appSite || host.endsWith(".$appSite"))

        fun blocks(url: String, host: String, pageHost: String?, kinds: Int): Boolean {
            if (domains?.contains(host) == true && !(listed && own(host))) {
                // ...unless a page rule makes an exception for it.
                return if (rules != null) !rules.excepted(url, pageHost, kinds) else filters == null || !filters.excepted(url, pageHost)
            }
            return if (rules != null) rules.blocks(url, pageHost, kinds) else filters?.blocks(url, pageHost) == true
        }

        /** The same for a page that a page on [pageHost] opens, or leaves for. */
        fun blocksPage(url: String, host: String, pageHost: String?): Boolean {
            if (rules == null || own(host)) return false
            return if (domains?.contains(host) == true) !rules.exceptedWindow(url, pageHost) else rules.blocksWindow(url, pageHost)
        }
    }

    fun setSiteOn(ctx: Context, on: Boolean) {
        siteOn = on
        prefs(ctx).edit().putBoolean(KEY_SITE_ON, on).apply()
    }

    /** Call from `shouldInterceptRequest`: a refusal for an ad, else null. */
    fun intercept(
        request: WebResourceRequest,
        pageHost: String?,
        host: String? = request.url.host?.lowercase(),
        path: String = request.url.path.orEmpty(),
        scheme: String? = request.url.scheme?.lowercase(),
        urlString: (() -> String)? = null,
    ): WebResourceResponse? {
        YouTubeAds.intercept(request, siteOn, host = host, path = path)?.let { return it }
        if (siteOn) Efficiency.intercept(request, pageHost, host = host, path = path)?.let { return it }
        if (!siteOn || request.isForMainFrame) return null
        if (scheme != "http" && scheme != "https") return null
        val h = host ?: return null
        if (OwnServer.own(h)) return null
        val f = ready() ?: return null
        val url = urlString?.invoke() ?: request.url.toString()
        // Whatever goes wrong with the lists, the page still loads.
        val ad = runCatching { f.blocks(url, h, pageHost, AdRules.kindsOf(request.requestHeaders?.get("Accept"))) }
            .onFailure { Log.w(TAG, "ad blocking: a request could not be checked", it) }.getOrDefault(false)
        if (!ad) return null
        return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    private val HIJACKED = listOf("mangaread.org", "weebcentral.com")
    private var refused: String? = null
    private var refusedAt = 0L

    /**
     * Whether [url], which a page on [from] opens as a window or leaves for, is an ad's page and stays closed. Sites do
     * that on any tap; when the user [tapped] a link that leads there, it is told, and opens when tapped once more.
     */
    fun refusesPage(ctx: Context, url: Uri, from: String?, tapped: () -> Boolean): Boolean {
        if (!siteOn || (url.scheme != "https" && url.scheme != "http")) return false
        val host = url.host?.lowercase() ?: return false
        // Sites whose ads move the whole page by themselves, to one that offers an app to install (MangaRead, 2 January 2027, under
        // addresses that no list knows): they are left by a link of theirs that was tapped, and by nothing else.
        val page = from?.lowercase()
        if (page != null && HIJACKED.any { Efficiency.matchesHost(page, it) } && AdFilters.registrable(page) != AdFilters.registrable(host) && !tapped()) {
            Log.i(TAG, "ad blocking: $page is not left for $host by itself")
            return true
        }
        if (filters?.blocksPage(url.toString(), host, from) != true) return false
        if (tapped()) {
            val now = SystemClock.elapsedRealtime()
            if (refused == host && now - refusedAt < AGAIN_MS) { refusedAt = now; return false }
            refused = host
            refusedAt = now
            Toast.makeText(ctx, ctx.getString(R.string.ad_page_refused, host), Toast.LENGTH_LONG).show()
        }
        Log.i(TAG, "ad blocking: a page on $host stays closed")
        return true
    }

    /** Makes [w] ready before its first page, and again when ad blocking is turned on or off in this app. */
    fun install(w: WebView) {
        AdHider.install(w, ::ask)
        if (scripts.put(w, siteOn) == siteOn) return
        YouTubeAds.install(w, siteOn)
        SiteTweaks.install(w, siteOn)
    }

    /** Call from `onPageStarted`. */
    fun pageStarted(w: WebView, host: String?) = YouTubeAds.late(w, siteOn, host)

    /** A page on [host] tells what it has ([AdHider]): answered with what of it to hide, once the lists are there. */
    private fun ask(host: String?, told: String, reply: JavaScriptReplyProxy) {
        if (!siteOn || host.isNullOrEmpty() || OwnServer.own(host)) return
        // The lists are there before "loading" ends.
        val f = filters ?: if (loading != null) { asked += { ask(host, told, reply) }; return } else filters ?: return
        val answer = f.rules?.let { AdHider.answer(it, host, told) } ?: if (f.rules == null) f.filters?.let { AdHider.answer(it, host, told) } else null
        if (answer != null) runCatching { reply.postMessage(answer) }
    }

    /** How long the first requests wait for the lists, at most. */
    private const val WAIT_MS = 1500L
    /** A link to a refused page opens when tapped again within this time. */
    private const val AGAIN_MS = 10_000L
    private const val TAG = "Wrappli"
    private const val KEY_SITE_ON = "blockAds"
}
