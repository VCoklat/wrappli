package net.wzmn.wrappli.shell

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.wzmn.wrappli.webmanifest.AdFilters
import java.util.WeakHashMap

/**
 * Lighter and kinder to the battery, and pages from the cache when offline:
 *
 * - YouTube plays VP9 or AV1 (smaller files than H.264) where this phone decodes them on a chip of
 *   its own, and H.264 elsewhere: decoding on the CPU costs more battery than the smaller file
 *   saves. No 60 fps, no HDR, no Ambient Mode, and at most 480p (short side) on all networks
 *   except Android TV.
 * - On mobile data (a metered network) and on a slow line ([SlowLine]) videos start at 360p.
 * - In Android's battery saver, pages run without animations and transitions.
 * - Without a connection, pages and their files come from the cache (whatever the site said
 *   about their age); with it back, from the network again.
 */
object Efficiency {
    private data class Installed(val on: Boolean, val light: Boolean, val powerSave: Boolean, val tv: Boolean)

    private val installed = WeakHashMap<WebView, Installed>()
    private val ytScripts = WeakHashMap<WebView, ScriptHandler>()
    private val saverScripts = WeakHashMap<WebView, ScriptHandler>()
    private val saver2 = WeakHashMap<WebView, ScriptHandler>()
    private val lazyScripts = WeakHashMap<WebView, ScriptHandler>()
    private val chatScripts = WeakHashMap<WebView, ScriptHandler>()
    private val dataScripts = WeakHashMap<WebView, ScriptHandler>()

    /** Pictures asked for from the menu on mobile data (kept until switched off there). */
    var imagesWanted = false

    /** The app's "Data and battery saver" setting. */
    var on = true

    /** On mobile data pictures wait for the menu's "Load images", unless asked for. */
    fun imagesOff(ctx: Context) = on && metered(ctx) && !imagesWanted

    /** Third-party trackers, analytics and chat widgets: slow to load, run on every page, cost battery. */
    private val TRACKERS = hashSetOf(
        "google-analytics.com", "googletagmanager.com", "analytics.google.com", "hotjar.com", "hotjar.io", "clarity.ms",
        "segment.io", "segment.com", "mixpanel.com", "amplitude.com", "fullstory.com", "newrelic.com", "nr-data.net",
        "intercom.io", "intercomcdn.com", "crisp.chat", "tawk.to", "zopim.com", "zdassets.com", "livechatinc.com",
        "quantserve.com", "scorecardresearch.com", "chartbeat.com", "chartbeat.net", "criteo.com", "criteo.net",
        "taboola.com", "outbrain.com", "adnxs.com", "moatads.com", "branch.io", "app.link", "onesignal.com",
        "bat.bing.com", "ads-twitter.com", "static.ads-twitter.com", "analytics.tiktok.com", "snap.licdn.com", "sentry.io", "sentry-cdn.com",
        "mc.yandex.ru", "mc.yandex.com",
        // what MangaRead's ads come with, and what moves its page to an app to install
        "pubadx.one", "wpadmngr.com", "magsrv.com",
    )

    private fun isTracker(host: String): Boolean {
        var at = 0
        while (true) {
            if (host.substring(at) in TRACKERS) return true
            val dot = host.indexOf('.', at)
            if (dot < 0 || dot >= host.length - 1) return false
            at = dot + 1
        }
    }

    fun matchesHost(host: String, domain: String) = host == domain || host.endsWith(".$domain")

    /** Dynamic social hosts that should stay on Chromium's native HTTP/3 + QUIC + Brotli cache and block web text fonts when saver is on. */
    fun isDynamicSocial(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val h = host.lowercase()
        return matchesHost(h, "facebook.com") || matchesHost(h, "instagram.com")
    }

    private fun isMetaTelemetry(host: String, path: String): Boolean {
        if (!matchesHost(host, "facebook.com") && !matchesHost(host, "instagram.com")) return false
        return path.startsWith("/ajax/bz") ||
            path.startsWith("/ajax/qm/") ||
            path == "/tr" || path.startsWith("/tr/") ||
            path.startsWith("/logging_client_events") ||
            path.startsWith("/api/v1/logging/")
    }

    private fun emptyJsonForMeta(request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse {
        val origin = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Origin", true) }?.value
        val headers = if (origin != null && origin.startsWith("https://") && isDynamicSocial(android.net.Uri.parse(origin).host)) {
            mapOf("Access-Control-Allow-Origin" to origin, "Access-Control-Allow-Credentials" to "true")
        } else {
            emptyMap()
        }
        return android.webkit.WebResourceResponse("application/json", "utf-8", 200, "OK", headers, java.io.ByteArrayInputStream("{}".toByteArray()))
    }

    /** Call from `shouldInterceptRequest`: a tracker of another site (or Meta telemetry beacon) is refused. */
    fun intercept(
        request: android.webkit.WebResourceRequest,
        pageHost: String?,
        host: String? = request.url.host?.lowercase(),
        path: String = request.url.path.orEmpty(),
    ): android.webkit.WebResourceResponse? {
        if (request.isForMainFrame) return null
        val h = host ?: return null
        if (isMetaTelemetry(h, path)) return emptyJsonForMeta(request)
        if (isMovingBanner(h, path)) return nothing()
        // Nearly every file is no tracker: that is seen first, and whose page it is only for the rest.
        if (!isTracker(h)) return null
        if (pageHost != null && AdFilters.registrable(pageHost.lowercase()) == AdFilters.registrable(h)) return null
        return nothing()
    }

    private fun nothing() = android.webkit.WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))

    /** MangaRead's moving banners: 6 MB, fetched anew at every start and drawn without end. Its pages of manga are no GIFs. */
    private fun isMovingBanner(host: String, path: String) =
        matchesHost(host, "mangaread.org") && path.startsWith("/wp-content/uploads/") && path.endsWith(".gif", true)

    private val FB_CDN = listOf("static.xx.fbcdn.net", "graph.facebook.com")
    private val IG_CDN = listOf("static.cdninstagram.com", "i.instagram.com", "graph.instagram.com")

    /** The site's address (and known Meta CDN hosts) looked up before the page asks for it: a faster first screen. */
    fun warmUp(host: String?) {
        if (host.isNullOrEmpty()) return
        val h = host.lowercase()
        val extra = when {
            matchesHost(h, "facebook.com") -> FB_CDN
            matchesHost(h, "instagram.com") -> IG_CDN
            matchesHost(h, "reddit.com") -> listOf("www.redditstatic.com", "preview.redd.it")
            matchesHost(h, "shopee.co.id") -> listOf("deo.shopeemobile.com", "down-id.img.susercontent.com")
            matchesHost(h, "yahoo.com") -> listOf("s.yimg.com", "login.yahoo.com")
            matchesHost(h, "antigravity.google.com") -> listOf("www.gstatic.com", "fonts.gstatic.com")
            else -> emptyList()
        }
        Thread {
            runCatching { java.net.InetAddress.getAllByName(h) }
            for (cdn in extra) runCatching { java.net.InetAddress.getAllByName(cdn) }
        }.start()
    }
    private val YT = setOf("https://youtube.com", "https://*.youtube.com")

    fun metered(ctx: Context): Boolean =
        (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    /** Mobile data, a line that turned out slow, or a phone whose memory a page was too much for: small videos. */
    fun light(ctx: Context): Boolean = metered(ctx) || SlowLine.slow || RendererGone.tight || littleMemory(ctx)

    private var little: Boolean? = null

    /** A phone sold with 3 GB or less (a Redmi 9C has 2): 480p from the start leaves too little for the page. */
    private fun littleMemory(ctx: Context): Boolean = little ?: run {
        val m = android.app.ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(m)
        (m.totalMem < 3_200_000_000L && !TvRemote.isTv(ctx)).also { little = it }
    }

    /**
     * No icon fetched for every page: the app has its own, and nothing shows the site's. And where memory is plenty
     * ([keepLast], 6 GB and more) the page before stays as it was for two minutes: going back shows it at once and fetches
     * nothing.
     */
    fun pages(w: WebView, keepLast: Boolean) {
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOWNLOAD_FAVICONS_ENABLED)) WebSettingsCompat.setDownloadFaviconsEnabled(w.settings, false)
        }
        if (!keepLast) return
        runCatching {
            val m = android.app.ActivityManager.MemoryInfo()
            (w.context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(m)
            if (m.totalMem < 5_300_000_000L) return
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE) || !WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE_SETTINGS)) return
            WebSettingsCompat.getBackForwardCacheSettings(w.settings).run { maxPagesInCache = 1; timeoutSeconds = 120 }
            WebSettingsCompat.setBackForwardCacheEnabled(w.settings, true)
        }
    }

    fun powerSave(ctx: Context): Boolean =
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode

    fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let(cm::getNetworkCapabilities) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Told by Android while [watch] runs: the connection works. Never the other way: "no connection" may be old after a sleep. */
    @Volatile private var knownOnline = false

    /** [online] for every request: Android is asked only while it has not said that the connection works. */
    fun onlineNow(ctx: Context): Boolean = knownOnline || online(ctx)

    /** Scripts for [w]'s pages from their start; again when the network or battery saver changed. */
    fun install(w: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val ctx = w.context
        val state = Installed(on = on, light = light(ctx), powerSave = powerSave(ctx), tv = TvRemote.isTv(ctx))
        if (installed[w] != state) {
            ytScripts.remove(w)?.remove()
            saverScripts.remove(w)?.remove()
            if (state.on) {
                val chip = chipFormats(ctx)
                runCatching { ytScripts[w] = WebViewCompat.addDocumentStartJavaScript(w, youTube(state.light, chip, state.tv), YT) }
                // Other sites' video too (Facebook Reels, Instagram, TikTok, etc.).
                runCatching { saverScripts[w] = WebViewCompat.addDocumentStartJavaScript(w, videoGuard(chip, state.tv), setOf("*")) }
            }
            saver2.remove(w)?.remove()
            if (state.powerSave) runCatching { saver2[w] = WebViewCompat.addDocumentStartJavaScript(w, SAVER, setOf("*")) }
            lazyScripts.remove(w)?.remove()
            if (state.on) runCatching { lazyScripts[w] = WebViewCompat.addDocumentStartJavaScript(w, LAZY, setOf("*")) }
            dataScripts.remove(w)?.remove()
            if (state.on) runCatching { dataScripts[w] = WebViewCompat.addDocumentStartJavaScript(w, saveData(state.light), setOf("*")) }
            chatScripts.remove(w)?.remove()
            if (state.on) runCatching { chatScripts[w] = WebViewCompat.addDocumentStartJavaScript(w, LIGHT_CHAT, setOf("https://web.whatsapp.com")) }
            installed[w] = state
        }
        w.settings.loadsImagesAutomatically = !imagesOff(ctx)
        applyCacheMode(w, online(ctx))
    }

    /** For older engines, which take no script for a page's start: when the page shows, before it fetches ahead. */
    fun late(w: WebView) {
        if (on && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) w.evaluateJavascript(saveData(light(w.context)), null)
    }

    /** False while "Keep a copy for offline use" or "Offline only" is on: [Offline] sets the cache mode then. */
    var manageCache = true

    fun applyCacheMode(w: WebView, online: Boolean) {
        if (!manageCache) return
        w.settings.cacheMode = if (online) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
    }

    /**
     * Follows the connection for [web] until [stop]: offline, the cache; back online, the network,
     * and a page that failed while offline is loaded again.
     */
    fun watch(ctx: Context, web: () -> WebView?, failedOffline: () -> Boolean, reload: () -> Unit): () -> Unit {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val main = Handler(Looper.getMainLooper())
        var last: Boolean? = null
        fun update() = main.post {
            val now = online(ctx)
            if (now == last) return@post
            last = now
            val w = web() ?: return@post
            applyCacheMode(w, now)
            if (now && failedOffline()) reload()
        }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { update() }
            override fun onLost(network: Network) { knownOnline = false; update() }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                knownOnline = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                update()
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
        update()
        return { knownOnline = false; runCatching { cm.unregisterNetworkCallback(cb) } }
    }

    /**
     * The video formats this phone decodes on a chip of its own, as Android names them. Looked up once
     * for each Android build: Android's list takes a moment, and this runs at every start.
     */
    private fun chipFormats(ctx: Context): Set<String> {
        val prefs = ctx.getSharedPreferences("wrappli", Context.MODE_PRIVATE)
        prefs.getString("chipFormats", null)?.split('\n')?.takeIf { it[0] == Build.FINGERPRINT }?.let { return it.drop(1).toSet() }
        val found = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && onChip(it) }
                .flatMap { it.supportedTypes.asList() }.map { it.lowercase() }.filter { it.startsWith("video/") }.toSet()
        }.getOrNull() ?: return emptySet()
        prefs.edit().putString("chipFormats", (listOf(Build.FINGERPRINT) + found).joinToString("\n")).apply()
        return found
    }

    /** Before Android 10 only a decoder's name tells; the browser engine goes by it too. */
    private fun onChip(codec: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= 29) return codec.isHardwareAccelerated
        val n = codec.name
        return (n.startsWith("OMX.") || n.startsWith("c2.")) && !n.startsWith("OMX.google.") && !n.startsWith("c2.android.") &&
            !n.startsWith("OMX.ffmpeg.", true) && !n.contains(".sw.", true) && !n.endsWith(".sw", true)
    }

    private fun youTube(metered: Boolean, chip: Set<String>, tv: Boolean) = """
(function(){
  if (window.__wrappliYtCodec) return; window.__wrappliYtCodec = true;
  var METERED = $metered, TV = $tv, MAX = TV ? 0 : 480;
  // What this phone's chip decodes; the CPU never does.
  var VP9 = ${"video/x-vnd.on2.vp9" in chip}, AV1 = ${"video/av01" in chip};
  // Hide YouTube Ambient Mode glow (extra blur compositing on every frame) on all networks.
  var ambCss = '#cinematics,#cinematics-container,ytd-watch-cinematics-renderer,.ytp-ambient-light,.html5-video-player .ytp-ambient-light,ytm-cinematic-watch-renderer,#ambient-light,cinematic-watch-effect{display:none!important;visibility:hidden!important}';
  function hideAmbient(){
    if (document.querySelector('style[data-wrappli-yt-eff]')) return;
    var root = document.head || document.documentElement; if (!root) return;
    var st = document.createElement('style'); st.setAttribute('data-wrappli-yt-eff',''); st.textContent = ambCss;
    root.appendChild(st);
  }
  hideAmbient();
  if (!document.querySelector('style[data-wrappli-yt-eff]')) document.addEventListener('DOMContentLoaded', hideAmbient, { once: true });
  // Cap preferred quality at 480p on all networks except Android TV (360p start on mobile data or a slow line).
  if (!TV) {
    try {
      var now = Date.now(), q = 360;
      if (!METERED) {
        var raw = localStorage.getItem('yt-player-quality');
        var old = raw && JSON.parse(JSON.parse(raw).data || '{}');
        var cur = old && +old.quality;
        q = (cur > 0 && cur <= MAX) ? cur : MAX;
      }
      localStorage.setItem('yt-player-quality', JSON.stringify({ data: JSON.stringify({ quality: q, previousQuality: q }), expiration: now + 2592000000, creation: now }));
    } catch(e){}
  }
  var setFor = '';
  function applyQuality(forceBg){
    var p = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
    if (!p) return;
    try {
      if (forceBg || window.__wrappliBgTiny) {
        if (p.setPlaybackQualityRange) p.setPlaybackQualityRange('tiny', 'tiny');
        if (p.setPlaybackQuality) p.setPlaybackQuality('tiny');
        return;
      }
      if (TV) return;
      if (METERED) {
        if (p.setPlaybackQualityRange) p.setPlaybackQualityRange('tiny', 'large');
        if (p.setPlaybackQuality) p.setPlaybackQuality('medium');
      } else if (p.setPlaybackQualityRange) {
        p.setPlaybackQualityRange('tiny', 'large');
      }
    } catch(e2){}
  }
  function onVideo(e){
    if (!(e.target instanceof HTMLVideoElement)) return;
    // (the app says so: with background play the page always counts as seen)
    var bg = !!window.__wrappliBgTiny;
    var id = (location.search.match(/[?&]v=([^&]+)/) || location.pathname.match(/shorts\/([^/?]+)/) || [])[1] || location.href;
    if (!bg && id === setFor) return;
    setFor = id;
    applyQuality(bg);
  }
  document.addEventListener('loadeddata', onVideo, true);
  document.addEventListener('play', onVideo, true);
  document.addEventListener('yt-navigate-finish', function(){ if (window.__wrappliBgTiny) applyQuality(true); });
  document.addEventListener('state-navigateend', function(){ if (window.__wrappliBgTiny) applyQuality(true); });
  function bad(t){
    if (typeof t !== 'string') return false;
    if (!VP9 && /vp0?9/i.test(t)) return true;
    if (!AV1 && /av01|av1/i.test(t)) return true;
    // HDR (10 bits a colour): bigger files, and many chips decode only the plain form.
    if (/vp0?9\.0?2|av01\.\d\.\d\d[MH]\.10/i.test(t)) return true;
    var fr = /framerate=(\d+)/.exec(t); if (fr && +fr[1] > 30) return true;
    var h = /(?:^|[\s;,])height=(\d+)/.exec(t), w = /(?:^|[\s;,])width=(\d+)/.exec(t);
    if (MAX && h) {
      var hv = +h[1], wv = w ? +w[1] : 0;
      if ((wv > 0 ? Math.min(wv, hv) : hv) > MAX) return true;
    }
    return false;
  }
  var MS = window.MediaSource;
  if (MS && MS.isTypeSupported) { var o = MS.isTypeSupported.bind(MS); MS.isTypeSupported = function(t){ return bad(t) ? false : o(t); }; }
  var cp = HTMLMediaElement.prototype.canPlayType;
  HTMLMediaElement.prototype.canPlayType = function(t){ return bad(t) ? '' : cp.call(this, t); };
  var mc = navigator.mediaCapabilities;
  if (mc && mc.decodingInfo) {
    var d = mc.decodingInfo.bind(mc);
    mc.decodingInfo = function(c){
      var v = c && c.video;
      var shortSide = v && v.height ? (v.width > 0 ? Math.min(v.width, v.height) : v.height) : 0;
      if (v && (bad(v.contentType) || (v.framerate > 30) || (MAX && shortSide > MAX)))
        return Promise.resolve({ supported: false, smooth: false, powerEfficient: false });
      return d(c);
    };
  }
})();
""".trimIndent()

    private fun videoGuard(chip: Set<String>, tv: Boolean) = """
(function(){
  if (window.__wrappliCap || /(^|\.)youtube\.com${'$'}/.test(location.hostname)) return; window.__wrappliCap = true;
  var VP9 = ${"video/x-vnd.on2.vp9" in chip}, AV1 = ${"video/av01" in chip}, MAX = ${if (tv) 0 else 480};
  function bad(t){
    if (typeof t !== 'string') return false;
    if (!VP9 && /vp0?9/i.test(t)) return true;
    if (!AV1 && /av01|av1/i.test(t)) return true;
    // HDR (10 bits a colour): bigger files, and many chips decode only the plain form.
    if (/vp0?9\.0?2|av01\.\d\.\d\d[MH]\.10/i.test(t)) return true;
    var fr = /framerate=(\d+)/.exec(t); if (fr && +fr[1] > 30) return true;
    var h = /(?:^|[\s;,])height=(\d+)/.exec(t), w = /(?:^|[\s;,])width=(\d+)/.exec(t);
    if (MAX && h) {
      var hv = +h[1], wv = w ? +w[1] : 0;
      if ((wv > 0 ? Math.min(wv, hv) : hv) > MAX) return true;
    }
    return false;
  }
  var MS = window.MediaSource;
  if (MS && MS.isTypeSupported) { var o = MS.isTypeSupported.bind(MS); MS.isTypeSupported = function(t){ return bad(t) ? false : o(t); }; }
  var cp = HTMLMediaElement.prototype.canPlayType;
  HTMLMediaElement.prototype.canPlayType = function(t){ return bad(t) ? '' : cp.call(this, t); };
  var mc = navigator.mediaCapabilities;
  if (mc && mc.decodingInfo) {
    var d = mc.decodingInfo.bind(mc);
    mc.decodingInfo = function(c){
      var v = c && c.video;
      var shortSide = v && v.height ? (v.width > 0 ? Math.min(v.width, v.height) : v.height) : 0;
      if (v && (bad(v.contentType) || (v.framerate > 30) || (MAX && shortSide > MAX)))
        return Promise.resolve({ supported: false, smooth: false, powerEfficient: false });
      return d(c);
    };
  }
})();
""".trimIndent()

    /**
     * What Chrome's own data saver told sites (`navigator.connection.saveData`): those that ask do not fetch the pages
     * behind every link ahead of time (Next.js, Nuxt, Gatsby, quicklink). On mobile data or a slow line ([light]) files
     * for pages that are only guessed at are not fetched either. And a click is reported to nobody on the side (`ping`).
     */
    private fun saveData(light: Boolean) = """
(function(){
  try {
    var c = navigator.connection; if (!c || c.saveData === true) return;
    Object.defineProperty(Object.getPrototypeOf(c), 'saveData', { get: function(){ return true; }, configurable: true, enumerable: true });
  } catch (e) {}
})();
(function(){
  if (window.__wrappliAhead) return; window.__wrappliAhead = true;
  addEventListener('click', function(e){
    var a = e.target && e.target.closest && e.target.closest('a[ping]'); if (a) a.removeAttribute('ping');
  }, true);
  if (!$light) return;
  var p = HTMLLinkElement.prototype, d = Object.getOwnPropertyDescriptor(p, 'rel');
  if (d && d.set) Object.defineProperty(p, 'rel', { get: d.get, set: function(v){ d.set.call(this, /^(prefetch|prerender)$/i.test(v) ? 'later' : v); }, configurable: true, enumerable: true });
})();
""".trimIndent()

    /** Pictures and frames far below the screen load when scrolled near. */
    private val LAZY = """
(function(){
  // WhatsApp Web changes its page all the time and loads its pictures itself.
  if (window.__wrappliLazy || /^web\.whatsapp\.com${'$'}/.test(location.hostname)) return; window.__wrappliLazy = true;
  var SKIP = { SVG:1, PATH:1, G:1, CIRCLE:1, RECT:1, LINE:1, POLYLINE:1, POLYGON:1, SCRIPT:1, STYLE:1, LINK:1, META:1, BR:1, HR:1, INPUT:1, TEXTAREA:1, OPTION:1 };
  // The first two are most likely in sight at once: told to wait, they came after the page's first layout.
  var early = 0;
  var imgs = document.getElementsByTagName('img'), frames = document.getElementsByTagName('iframe');
  function setImg(e){
    if (e.tagName === 'IMG' && early < 2 && document.readyState === 'loading' && !e.hasAttribute('loading')) { early++; e.setAttribute('loading', 'eager'); }
    if (!e.hasAttribute('loading')) e.setAttribute('loading', 'lazy');
    if (e.tagName === 'IMG' && !e.hasAttribute('decoding')) e.setAttribute('decoding', 'async');
  }
  function mark(n){
    if (!n || n.nodeType !== 1) return;
    var tag = n.tagName;
    if (SKIP[tag]) return;
    if (tag === 'IMG' || tag === 'IFRAME') { setImg(n); return; }
    if (n.childElementCount > 0 && n.querySelectorAll) {
      var list = n.querySelectorAll(frames.length ? 'img,iframe' : 'img');
      for (var k = 0; k < list.length; k++) setImg(list[k]);
    }
  }
  new MutationObserver(function(ms){ if (!imgs.length && !frames.length) return; for (var i = 0; i < ms.length; i++) for (var j = 0; j < ms[i].addedNodes.length; j++) mark(ms[i].addedNodes[j]); })
    .observe(document.documentElement, { childList: true, subtree: true });
})();
""".trimIndent()

    /**
     * WhatsApp Web without its slides, fades, blur and chat wallpaper: a slow phone drew those for every message and
     * every opened chat. Very short rather than none, so what waits for their end still hears of it, and once, so a
     * spinner does not turn for ever.
     */
    private val LIGHT_CHAT = """
(function(){
  if (window.__wrappliChat) return; window.__wrappliChat = true;
  var sheet = new CSSStyleSheet();
  sheet.replaceSync('*,*::before,*::after{animation-duration:.01ms!important;animation-delay:0s!important;animation-iteration-count:1!important;transition-duration:.01ms!important;transition-delay:0s!important;scroll-behavior:auto!important;-webkit-backdrop-filter:none!important;backdrop-filter:none!important}' +
    '[data-asset-chat-background-light],[data-asset-chat-background-dark]{background-image:none!important}');
  document.adoptedStyleSheets = [].concat(Array.prototype.slice.call(document.adoptedStyleSheets), sheet);
})();
""".trimIndent()

    private val SAVER = """
(function(){
  if (window.top !== window) return;
  var st = document.createElement('style');
  st.textContent = '*,*::before,*::after{animation-duration:0s!important;animation-delay:0s!important;transition:none!important;scroll-behavior:auto!important}';
  (document.head || document.documentElement).appendChild(st);
  try { Object.defineProperty(window, 'matchMedia', { value: (function(m){ return function(q){ return /prefers-reduced-motion:\s*reduce/.test(q) ? { matches: true, media: q, addListener: function(){}, removeListener: function(){}, addEventListener: function(){}, removeEventListener: function(){} } : m(q); }; })(window.matchMedia.bind(window)) }); } catch(e){}
})();
""".trimIndent()
}
