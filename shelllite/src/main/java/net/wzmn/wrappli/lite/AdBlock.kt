package net.wzmn.wrappli.lite

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import net.wzmn.wrappli.webmanifest.AdFilters
import net.wzmn.wrappli.webmanifest.AdRules
import net.wzmn.wrappli.webmanifest.DomainSet
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.nio.channels.FileChannel

/**
 * Ad, tracker, font, and heavy-embed blocking for Android 5.1+ (`:shelllite`).
 *
 * When Wrappli Manager is installed on the same device, maps the manager's shared `domains.bin`
 * ([DomainSet]) and `rules.bin` ([AdRules]) read-only via [LiteLink] with zero memory copy.
 * When running standalone (e.g., exported APK on another phone), falls back to the built-in
 * host blocklist and YouTube ad blocker.
 */
object AdBlock {
    private const val TAG = "WrappliLite"

    private class ManagerLists(val domains: DomainSet?, val rules: AdRules?, appHost: String?) {
        private val appSite = appHost?.let(AdFilters::registrable)
        private val listed = appHost != null && domains?.contains(appHost) == true

        private fun own(host: String) = appSite != null && (host == appSite || host.endsWith(".$appSite"))

        /** Both files are there: the manager's word is final, and the built-in list is not asked. */
        val complete = domains != null && rules != null

        fun blocks(url: String, host: String, pageHost: String?, kinds: Int): Boolean {
            if (domains?.contains(host) == true && !(listed && own(host))) {
                return rules == null || !rules.excepted(url, pageHost, kinds)
            }
            return rules?.blocks(url, pageHost, kinds) == true
        }
    }

    @Volatile private var managerLists: ManagerLists? = null
    @Volatile private var managerOff = false
    @Volatile private var loadedVersion = 0L
    @Volatile private var loading = false
    /** The last [hideScript], for these lists and this host: asked for twice on every page. */
    @Volatile private var hidden: Triple<ManagerLists, String, String?>? = null

    private val HOSTS = setOf(
        "doubleclick.net", "googleadservices.com", "googlesyndication.com", "googletagservices.com",
        "imasdk.googleapis.com", "adservice.google.com", "google-analytics.com", "googletagmanager.com",
        "analytics.google.com", "amazon-adsystem.com", "adnxs.com", "adsrvr.org", "criteo.com",
        "criteo.net", "taboola.com", "outbrain.com", "pubmatic.com", "rubiconproject.com",
        "openx.net", "scorecardresearch.com", "moatads.com", "popads.net", "propellerads.com",
        "exoclick.com", "mgid.com", "connect.facebook.net", "hotjar.com", "hotjar.io", "clarity.ms",
        "segment.io", "mixpanel.com", "amplitude.com", "fullstory.com", "newrelic.com", "nr-data.net",
        "quantserve.com", "chartbeat.com", "chartbeat.net", "branch.io", "onesignal.com",
        "bat.bing.com", "ads-twitter.com", "analytics.tiktok.com", "snap.licdn.com", "sentry.io",
    )

    private val HEAVY_EMBEDS = listOf(
        "disqus.com", "disquscdn.com", "platform.twitter.com", "syndication.twitter.com", "connect.facebook.net",
        "addthis.com", "addtoany.com", "sharethis.com", "platform.linkedin.com", "assets.pinterest.com", "cdn.embedly.com",
        "js.driftt.com", "drift.com", "js.hs-scripts.com", "js.hsforms.net", "js.usemessages.com", "widget.trustpilot.com",
        "embed.tawk.to", "static.zdassets.com", "widget.intercom.io", "client.crisp.chat", "cdn.livechatinc.com",
        "apis.google.com", "maps.googleapis.com", "maps.gstatic.com", "www.instagram.com/embed", "s.pinimg.com",
    )

    private val FONT_HOSTS = setOf(
        "fonts.gstatic.com", "fonts.googleapis.com", "use.typekit.net",
        "p.typekit.net", "fonts.bunny.net", "use.fontawesome.com",
    )
    private val FONT_EXT = Regex("\\.(woff2?|ttf|otf|eot)$", RegexOption.IGNORE_CASE)
    private val ICON_FONT = Regex("icon|awesome|material|symbol|glyph|fa-", RegexOption.IGNORE_CASE)

    private val OWN_NAMES = setOf(
        "youtube.com", "facebook.com", "instagram.com", "threads.net", "threads.com", "tiktok.com",
        "x.com", "twitter.com", "whatsapp.com", "telegram.org", "netflix.com", "spotify.com",
    )

    /** Asynchronously maps Wrappli Manager's filter lists when available. */
    fun start(link: LiteLink, appHost: String?) {
        if (loading || managerLists != null) return
        recheck(link, appHost)
    }

    /** Checks Wrappli Manager for updated adblock lists; maps them read-only if newer. */
    fun recheck(link: LiteLink, appHost: String?) {
        if (loading) return
        loading = true
        Thread({
            try {
                loadFromManager(link, appHost)
            } catch (e: Exception) {
                Log.w(TAG, "adblock link: ${e.message}")
            } finally {
                loading = false
            }
        }, "wrappli-lite-adblock").apply { isDaemon = true; start() }
    }

    @Suppress("DEPRECATION")
    private fun loadFromManager(link: LiteLink, appHost: String?) {
        val answer = link.call("adblock") ?: return
        val version = answer.getLong("version", 0L)
        if (version == 0L) {
            closeAll(answer)
            managerOff = true
            managerLists = null
            loadedVersion = 0L
            return
        }
        managerOff = false
        if (version == loadedVersion && managerLists != null) {
            closeAll(answer)
            return
        }
        val domains = answer.getParcelable<ParcelFileDescriptor>("domains")?.let { fd ->
            fd.use {
                FileInputStream(it.fileDescriptor).channel.use { ch ->
                    DomainSet.read(ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size()))
                }
            }
        }
        val rules = answer.getParcelable<ParcelFileDescriptor>("rules")?.let { fd ->
            fd.use {
                FileInputStream(it.fileDescriptor).channel.use { ch ->
                    AdRules.read(ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size()))
                }
            }
        }
        runCatching { answer.getParcelable<ParcelFileDescriptor>("filters")?.close() }
        if (domains != null || rules != null) {
            managerLists = ManagerLists(domains, rules, appHost)
            loadedVersion = version
        }
    }

    @Suppress("DEPRECATION")
    private fun closeAll(bundle: android.os.Bundle) {
        for (k in listOf("domains", "rules", "filters")) {
            runCatching { bundle.getParcelable<ParcelFileDescriptor>(k)?.close() }
        }
    }

    fun isDynamicSocial(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val h = host.lowercase()
        return h == "facebook.com" || h.endsWith(".facebook.com") || h == "instagram.com" || h.endsWith(".instagram.com")
    }

    private fun isMetaTelemetry(host: String, path: String): Boolean {
        if (host != "facebook.com" && !host.endsWith(".facebook.com") &&
            host != "instagram.com" && !host.endsWith(".instagram.com")
        ) return false
        return path.startsWith("/ajax/bz") ||
            path.startsWith("/ajax/qm/") ||
            path == "/tr" || path.startsWith("/tr/") ||
            path.startsWith("/logging_client_events") ||
            path.startsWith("/api/v1/logging/")
    }

    /** Returns an empty JSON 200 response for safe Meta telemetry endpoints, with matching FB/IG CORS headers if needed. */
    fun metaTelemetryResponse(
        request: WebResourceRequest,
        host: String? = request.url.host?.lowercase(),
        path: String = request.url.path.orEmpty(),
    ): WebResourceResponse? {
        if (request.isForMainFrame || managerOff) return null
        val h = host ?: return null
        if (!isMetaTelemetry(h, path)) return null
        val origin = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Origin", true) }?.value
        val headers = if (origin != null && origin.startsWith("https://") && isDynamicSocial(android.net.Uri.parse(origin).host)) {
            mapOf("Access-Control-Allow-Origin" to origin, "Access-Control-Allow-Credentials" to "true")
        } else {
            emptyMap()
        }
        return WebResourceResponse("application/json", "utf-8", 200, "OK", headers, ByteArrayInputStream("{}".toByteArray()))
    }

    fun blocks(
        request: WebResourceRequest,
        pageHost: String?,
        ownHost: Boolean,
        host: String? = request.url.host?.lowercase(),
        path: String = request.url.path.orEmpty(),
    ): Boolean {
        if (request.isForMainFrame) return false
        if (managerOff) return false
        val h = host ?: return false
        // Moving banners of 6 MB, fetched anew at every start (Efficiency.kt in the other template).
        if ((h == "mangaread.org" || h.endsWith(".mangaread.org")) && path.startsWith("/wp-content/uploads/") && path.endsWith(".gif", true)) return true
        if (h == "youtube.com" || h.endsWith(".youtube.com")) {
            if (path.startsWith("/pagead/") || path.startsWith("/api/stats/ads") || path.startsWith("/ptracking") ||
                path.contains("get_midroll_info") || path.startsWith("/youtubei/v1/log_event")
            ) return true
        }
        val lists = managerLists
        if (lists != null) {
            val url = request.url.toString()
            if (url.startsWith("http") && lists.blocks(url, h, pageHost, AdRules.kindsOf(request.requestHeaders?.get("Accept")))) {
                return true
            }
            // What the lists let through (an exception, a site of their own) stays let through.
            if (lists.complete) return false
        }
        if (ownHost) return false
        var at = h
        while (true) {
            if (at in HOSTS) return true
            val dot = at.indexOf('.')
            if (dot < 0) return false
            at = at.substring(dot + 1)
        }
    }

    /** Optional font and heavy third-party embed blocking (honors `blockFonts` and `blockHeavyScripts`). */
    fun blocksExtra(
        request: WebResourceRequest,
        pageHost: String?,
        blockFonts: Boolean,
        blockHeavy: Boolean,
        host: String? = request.url.host?.lowercase(),
        path: String = request.url.path.orEmpty(),
    ): Boolean {
        if (request.isForMainFrame || (!blockFonts && !blockHeavy)) return false
        val h = host ?: return false
        if (blockFonts && (FONT_EXT.containsMatchIn(path) || (h in FONT_HOSTS && !path.contains("icon", true))) &&
            !ICON_FONT.containsMatchIn(request.url.toString())
        ) return true
        if (blockHeavy) {
            // The short list first: whose page it is only matters for a file that is on it.
            val hp = h + path
            if (HEAVY_EMBEDS.any { entry -> if ('/' in entry) hp.startsWith(entry) else h == entry || h.endsWith(".$entry") } &&
                (pageHost == null || AdFilters.registrable(pageHost.lowercase()) != AdFilters.registrable(h))
            ) return true
        }
        return false
    }

    /** Cosmetic hiding CSS from mapped [AdRules], injected via ES5 `<style>` (works on old WebViews). */
    fun hideScript(host: String?): String? {
        if (managerOff || host.isNullOrEmpty()) return null
        val lists = managerLists ?: return null
        val rules = lists.rules ?: return null
        val h = host.lowercase()
        hidden?.let { if (it.first === lists && it.second == h) return it.third }
        return buildHideScript(rules, h).also { hidden = Triple(lists, h, it) }
    }

    private fun buildHideScript(rules: AdRules, h: String): String? {
        val own = AdFilters.registrable(h) in OWN_NAMES
        val hiding = rules.site(h).begin(own = own)
        if (hiding.isEmpty) return null
        val css = buildString {
            for (g in hiding.groups) {
                if (g.isNotEmpty()) {
                    append(g.replace(AdRules.SEPARATOR, ","))
                    append("{display:none!important}")
                }
            }
            for (r in hiding.rules) {
                if (r.isNotEmpty()) append(r)
            }
        }
        if (css.isEmpty()) return null
        return "(function(){var id='__wr_hide';if(document.getElementById(id))return;" +
            "var s=document.createElement('style');s.id=id;s.textContent=${JSONObject.quote(css)};" +
            "(document.head||document.documentElement).appendChild(s);})();"
    }

    fun empty() = WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /** Only without slides and blur; their own parts stay as they are. */
    private val CALM = listOf("mail.yahoo.com", "shopee.co.id", "weebcentral.com", "claude.ai", "mangaread.org")

    /** ES5 site tweaks for TikTok, Facebook, Reddit, and Instagram (without CSS `:has`). */
    fun siteTweakScript(host: String?, ads: Boolean): String? {
        val h = host?.lowercase() ?: return null
        val body = when {
            h == "tiktok.com" || h.endsWith(".tiktok.com") -> TWEAK_TIKTOK
            h == "facebook.com" || h.endsWith(".facebook.com") -> TWEAK_FACEBOOK
            h == "reddit.com" || h.endsWith(".reddit.com") -> TWEAK_REDDIT
            h == "instagram.com" || h.endsWith(".instagram.com") -> TWEAK_INSTAGRAM
            CALM.any { h == it || h.endsWith(".$it") } -> "\n  css(QUIET);\n"
            else -> return null
        }
        return TWEAK_COMMON.replace("__ADS__", ads.toString()) + body + "\n})();"
    }

    /**
     * YouTube's player ads. Written in ES5 and without CSS `:has`: the WebView on Android 5 stops
     * updating around Chrome 95 and may be much older.
     */
    const val YOUTUBE_SCRIPT = """
(function(){
  if (window.__wrappliYtAds) return; window.__wrappliYtAds = true;
  var KEYS = ['adPlacements','playerAds','adSlots','adBreakHeartbeatParams'];
  function strip(o){
    if (!o || typeof o !== 'object') return;
    for (var i = 0; i < KEYS.length; i++) if (KEYS[i] in o) delete o[KEYS[i]];
  }
  // Where YouTube puts the player's answer: by itself, in playerResponse, in a list of those (get_watch), and in what
  // m.youtube.com fetches ahead for the next video (resolve_url). In Shorts an ad is an entry of the list.
  function prune(o){
    if (!o || typeof o !== 'object') return o;
    try {
      if (Array.isArray(o)) {
        if (o.length <= 50) for (var i = 0; i < o.length; i++) if (o[i] && typeof o[i] === 'object') { strip(o[i]); strip(o[i].playerResponse); }
        return o;
      }
      strip(o); strip(o.playerResponse);
      var w = o.endpoint && o.endpoint.watchEndpoint, ahead = w && w.unserializedPrefetchData;
      if (ahead) strip(ahead.playerResponse);
      if (Array.isArray(o.entries)) for (var j = o.entries.length - 1; j >= 0; j--) {
        var c = o.entries[j] && o.entries[j].command, r = c && c.reelWatchEndpoint;
        if (r && r.adClientParams && r.adClientParams.isAd) o.entries.splice(j, 1);
      }
    } catch(e){}
    return o;
  }
  var parse = JSON.parse;
  JSON.parse = function(){ return prune(parse.apply(this, arguments)); };
  if (window.Response && Response.prototype.json) {
    var json = Response.prototype.json;
    Response.prototype.json = function(){ return json.apply(this, arguments).then(prune); };
  }
  prune(window.ytInitialPlayerResponse);
  var css = 'ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,ytd-banner-promo-renderer,ytd-promoted-sparkles-web-renderer,'
    + 'ytd-promoted-video-renderer,ytd-display-ad-renderer,#player-ads,#masthead-ad,ytm-promoted-sparkles-web-renderer,'
    + 'ytm-promoted-video-renderer,ytm-companion-ad-renderer,ytm-statement-banner-renderer,ad-slot-renderer,ytm-ad-slot-renderer,'
    + '.ytp-ad-overlay-container,.ytp-ad-message-container{display:none!important}';
  var st = document.createElement('style'); st.textContent = css;
  (document.head || document.documentElement).appendChild(st);
  // Nothing runs on a timer until an ad plays: the player's class tells when.
  var muted = false, wasMuted = false, ended = '', retry = 0, player = null, playerWatch = null, finder = null, pending = 0;
  function find(){ return document.getElementById('movie_player') || document.querySelector('.html5-video-player'); }
  function tick(){
    var p = player && document.contains(player) ? player : find();
    var v = (p && p.querySelector('video')) || document.querySelector('video');
    if (v && p && (p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting'))) {
      if (!muted) { muted = true; wasMuted = v.muted; v.muted = true; }
      // (once: sent there again and again it never ends; and never the video itself)
      if (isFinite(v.duration) && v.duration > 0 && v.duration < 600 && v.currentSrc + v.duration !== ended) { ended = v.currentSrc + v.duration; try { v.currentTime = v.duration - 0.05; } catch(e){} }
      var skip = document.querySelectorAll('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');
      for (var i = 0; i < skip.length; i++) { try { skip[i].click(); } catch(e){} }
      if (!retry) retry = setInterval(tick, 700);
    } else {
      ended = '';
      if (retry) { clearInterval(retry); retry = 0; }
      if (muted && v) { muted = false; v.muted = wasMuted; }
    }
  }
  function attach(){
    pending = 0;
    var p = find();
    if (p !== player) {
      if (playerWatch) { playerWatch.disconnect(); playerWatch = null; }
      player = p;
      if (p) {
        playerWatch = new MutationObserver(tick);
        playerWatch.observe(p, { attributes: true, attributeFilter: ['class'] });
      }
    }
    if (p && finder) { finder.disconnect(); finder = null; }
    if (!p) {
      var path = location.pathname;
      var wants = path.indexOf('/watch') === 0 || path.indexOf('/shorts') === 0 || path.indexOf('/live') === 0 || path.indexOf('/embed') === 0;
      if (!wants && finder) { finder.disconnect(); finder = null; }
      else if (wants && !finder) {
        finder = new MutationObserver(later);
        finder.observe(document.documentElement, { childList: true, subtree: true });
      }
    }
    tick();
  }
  function later(){ if (!pending) pending = setTimeout(attach, 500); }
  if (window.MutationObserver) {
    document.addEventListener('yt-navigate-finish', later);
    document.addEventListener('state-navigateend', later);
    var media = function(e){ if (e.target && e.target.tagName === 'VIDEO') attach(); };
    document.addEventListener('loadstart', media, true);
    document.addEventListener('play', media, true);
    attach();
  } else {
    setInterval(tick, 700);
  }
})();
"""

    @Volatile private var cachedChipFormats: Set<String>? = null

    /** Video formats decoded in hardware on this device, cached per Android build. */
    private fun chipFormats(ctx: Context): Set<String> {
        cachedChipFormats?.let { return it }
        val prefs = ctx.getSharedPreferences("wrappli_lite", Context.MODE_PRIVATE)
        prefs.getString("chipFormats", null)?.split('\n')?.takeIf { it[0] == Build.FINGERPRINT }?.let {
            return it.drop(1).toSet().also { found -> cachedChipFormats = found }
        }
        val found = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && onChip(it) }
                .flatMap { it.supportedTypes.asList() }.map { it.lowercase() }.filter { it.startsWith("video/") }.toSet()
        }.getOrNull() ?: return emptySet()
        prefs.edit().putString("chipFormats", (listOf(Build.FINGERPRINT) + found).joinToString("\n")).apply()
        cachedChipFormats = found
        return found
    }

    private fun onChip(codec: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= 29) return codec.isHardwareAccelerated
        val n = codec.name
        return (n.startsWith("OMX.") || n.startsWith("c2.")) && !n.startsWith("OMX.google.") && !n.startsWith("c2.android.") &&
            !n.startsWith("OMX.ffmpeg.", true) && !n.contains(".sw.", true) && !n.endsWith(".sw", true)
    }

    /** API 21-safe Android TV check matching :shell's TvRemote.isTv. */
    private fun isTv(ctx: Context): Boolean =
        ctx.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION ||
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    /** ES5 YouTube codec guard (hardware VP9/AV1 only), no HDR/60fps, 480p short-side cap except Android TV, and Ambient Mode hidden on all networks. */
    fun youTubeSaverScript(ctx: Context, metered: Boolean): String {
        val chip = chipFormats(ctx)
        val vp9 = "video/x-vnd.on2.vp9" in chip
        val av1 = "video/av01" in chip
        val tv = isTv(ctx)
        return """
(function(){
  if (window.__wrappliYtCodec) return; window.__wrappliYtCodec = true;
  var METERED = $metered, TV = $tv, MAX = TV ? 0 : 480;
  var VP9 = $vp9, AV1 = $av1;
  var ambCss = '#cinematics,#cinematics-container,ytd-watch-cinematics-renderer,.ytp-ambient-light,.html5-video-player .ytp-ambient-light,ytm-cinematic-watch-renderer,#ambient-light,cinematic-watch-effect{display:none!important;visibility:hidden!important}';
  if (!document.querySelector('style[data-wrappli-yt-eff]')) {
    var st = document.createElement('style'); st.setAttribute('data-wrappli-yt-eff',''); st.textContent = ambCss;
    (document.head || document.documentElement).appendChild(st);
  }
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
  document.addEventListener('loadeddata', function(e){
    if (!(e.target && e.target.tagName === 'VIDEO')) return;
    var id = (location.search.match(/[?&]v=([^&]+)/) || location.pathname.match(/shorts\/([^/?]+)/) || [])[1] || location.href;
    if (id === setFor) return; setFor = id;
    if (TV) return;
    var p = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
    try {
      if (METERED) {
        if (p && p.setPlaybackQualityRange) p.setPlaybackQualityRange('tiny', 'large');
        if (p && p.setPlaybackQuality) p.setPlaybackQuality('medium');
      } else if (p && p.setPlaybackQualityRange) {
        p.setPlaybackQualityRange('tiny', 'large');
      }
    } catch(e2){}
  }, true);
  function bad(t){
    if (typeof t !== 'string') return false;
    if (!VP9 && /vp0?9/i.test(t)) return true;
    if (!AV1 && /av01|av1/i.test(t)) return true;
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
  if (MS && MS.isTypeSupported) { var o = MS.isTypeSupported; MS.isTypeSupported = function(t){ return bad(t) ? false : o.call(MS, t); }; }
  if (window.HTMLMediaElement && HTMLMediaElement.prototype.canPlayType) {
    var cp = HTMLMediaElement.prototype.canPlayType;
    HTMLMediaElement.prototype.canPlayType = function(t){ return bad(t) ? '' : cp.call(this, t); };
  }
  var mc = navigator.mediaCapabilities;
  if (mc && mc.decodingInfo) {
    var d = mc.decodingInfo;
    mc.decodingInfo = function(c){
      var v = c && c.video;
      var shortSide = v && v.height ? (v.width > 0 ? Math.min(v.width, v.height) : v.height) : 0;
      if (v && (bad(v.contentType) || v.framerate > 30 || (MAX && shortSide > MAX)))
        return Promise.resolve({ supported: false, smooth: false, powerEfficient: false });
      return d.call(mc, c);
    };
  }
})();
""".trimIndent()
    }

    /** ES5 video guard (hardware VP9/AV1 only, no HDR/60fps, 480p short-side cap except Android TV, canPlayType) for non-YouTube sites on all networks. */
    fun videoGuardScript(ctx: Context): String {
        val chip = chipFormats(ctx)
        val vp9 = "video/x-vnd.on2.vp9" in chip
        val av1 = "video/av01" in chip
        val max = if (isTv(ctx)) 0 else 480
        return """
(function(){
  if (window.__wrappliCap || /(^|\.)youtube\.com$/.test(location.hostname)) return; window.__wrappliCap = true;
  var VP9 = $vp9, AV1 = $av1, MAX = $max;
  function bad(t){
    if (typeof t !== 'string') return false;
    if (!VP9 && /vp0?9/i.test(t)) return true;
    if (!AV1 && /av01|av1/i.test(t)) return true;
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
  if (MS && MS.isTypeSupported) { var o = MS.isTypeSupported; MS.isTypeSupported = function(t){ return bad(t) ? false : o.call(MS, t); }; }
  if (window.HTMLMediaElement && HTMLMediaElement.prototype.canPlayType) {
    var cp = HTMLMediaElement.prototype.canPlayType;
    HTMLMediaElement.prototype.canPlayType = function(t){ return bad(t) ? '' : cp.call(this, t); };
  }
  var mc = navigator.mediaCapabilities;
  if (mc && mc.decodingInfo) {
    var d = mc.decodingInfo;
    mc.decodingInfo = function(c){
      var v = c && c.video;
      var shortSide = v && v.height ? (v.width > 0 ? Math.min(v.width, v.height) : v.height) : 0;
      if (v && (bad(v.contentType) || v.framerate > 30 || (MAX && shortSide > MAX)))
        return Promise.resolve({ supported: false, smooth: false, powerEfficient: false });
      return d.call(mc, c);
    };
  }
})();
""".trimIndent()
    }

    /** Lightweight ES5 data/battery saver: lazy images on all networks, no autoplay video on metered networks. */
    fun saverScript(metered: Boolean) = """
(function(){
  if (window.__wrappliLiteSaver) return; window.__wrappliLiteSaver = true;
  var METERED = $metered;
  var SKIP = { SVG:1, PATH:1, G:1, CIRCLE:1, RECT:1, LINE:1, SCRIPT:1, STYLE:1, LINK:1, META:1, BR:1, HR:1, INPUT:1 };
  function image(i){
    if (!i.hasAttribute('loading')) i.setAttribute('loading', 'lazy');
    if (!i.hasAttribute('decoding')) i.setAttribute('decoding', 'async');
  }
  function video(v){
    if (v.hasAttribute('data-wr-s')) return;
    v.setAttribute('data-wr-s', '1'); v.preload = 'none'; v.autoplay = false;
  }
  function mark(root){
    if (root.tagName === 'IMG') return image(root);
    if (root.tagName === 'VIDEO') return METERED ? video(root) : undefined;
    var imgs = root.querySelectorAll('img:not([loading]),img:not([decoding])');
    for (var i = 0; i < imgs.length; i++) image(imgs[i]);
    if (METERED) {
      var vids = root.querySelectorAll('video:not([data-wr-s])');
      for (var j = 0; j < vids.length; j++) video(vids[j]);
    }
  }
  // Sites that ask do not fetch the pages behind their links ahead of time.
  try {
    var c = navigator.connection;
    if (c && c.saveData !== true) Object.defineProperty(Object.getPrototypeOf(c), 'saveData', { get: function(){ return true; }, configurable: true, enumerable: true });
  } catch (e) {}
  mark(document);
  if (window.MutationObserver) {
    // Only what was added, not the whole page again: in a long feed that is most of the work.
    var pending = false, fresh = [];
    new MutationObserver(function(ms){
      for (var i = 0; i < ms.length; i++) {
        var added = ms[i].addedNodes;
        for (var j = 0; j < added.length; j++) {
          var n = added[j];
          if (n && n.nodeType === 1 && !SKIP[n.tagName]) fresh.push(n);
        }
      }
      if (pending || !fresh.length) return;
      pending = true;
      setTimeout(function(){
        pending = false;
        var l = fresh; fresh = [];
        // so many at once: one look at the whole is less
        if (l.length > 300) return mark(document);
        for (var i = 0; i < l.length; i++) if (l[i].isConnected !== false) mark(l[i]);
      }, 250);
    }).observe(document.documentElement, { childList: true, subtree: true });
  }
})();
""".trimIndent()

    /** ES5 CSS dark mode for light sites when `darkenSites` is enabled (disabled during fullscreen video to save GPU). */
    const val DARKEN_SCRIPT = """
(function(){
  var s = document.getElementById('__wr_dark');
  if (!s) {
    s = document.createElement('style'); s.id = '__wr_dark';
    s.textContent = 'html{filter:invert(90%) hue-rotate(180deg)!important;background:#111!important}'
      + 'img,video,picture,canvas,svg,iframe{filter:invert(100%) hue-rotate(180deg)!important}';
    (document.head || document.documentElement).appendChild(s);
  }
  if (!window.__wrappliDarkWatch) {
    window.__wrappliDarkWatch = true;
    var sync = function(){ s.disabled = !!(document.fullscreenElement || document.webkitFullscreenElement); };
    document.addEventListener('fullscreenchange', sync, true);
    document.addEventListener('webkitfullscreenchange', sync, true);
    sync();
  }
})();
"""

    private const val TWEAK_COMMON = """
(function(){
  if (window.top !== window || window.__wrappliTweaks) return; window.__wrappliTweaks = true;
  var ADS = __ADS__;
  var SKIP = { SVG:1, PATH:1, G:1, CIRCLE:1, RECT:1, LINE:1, SCRIPT:1, STYLE:1, LINK:1, META:1, BR:1, HR:1 };
  var QUIET = '*,*::before,*::after{transition-duration:.01ms!important;transition-delay:0s!important;scroll-behavior:auto!important;-webkit-backdrop-filter:none!important;backdrop-filter:none!important}';
  function css(t){ var s = document.createElement('style'); s.textContent = t; (document.head || document.documentElement).appendChild(s); }
  function watch(f){
    var pending = false, nodes = [];
    function run(){ pending = false; var batch = nodes; nodes = []; f(batch); }
    f(null);
    if (window.MutationObserver) {
      new MutationObserver(function(ms){
        var hit = false;
        for (var i = 0; i < ms.length; i++) {
          var added = ms[i].addedNodes;
          for (var j = 0; j < added.length; j++) {
            var n = added[j];
            if (n && n.nodeType === 1 && !SKIP[n.tagName] && (n.tagName === 'VIDEO' || n.childElementCount > 0)) {
              nodes.push(n); hit = true;
            }
          }
        }
        if (hit && !pending) { pending = true; setTimeout(run, 250); }
      }).observe(document.body || document.documentElement, { childList: true, subtree: true });
    }
  }
  // A page that is held in place for a question keeps its place in "top": let go without that, it began again at the top.
  function letGo(e, st){
    var d = document.querySelectorAll('[role="dialog"]');
    for (var i = 0; i < d.length; i++) if (d[i].offsetHeight > 0) return;
    var y = -parseInt(e.style.top || st.top || '0', 10);
    e.style.removeProperty('position');
    if (y > 0) { e.style.removeProperty('top'); window.scrollTo(0, y); }
  }
  function unlockScroll(){
    var els = [document.documentElement, document.body];
    for (var i = 0; i < els.length; i++) {
      var e = els[i]; if (!e) continue;
      var st = window.getComputedStyle ? getComputedStyle(e) : null;
      if (st && (st.overflow === 'hidden' || st.overflowY === 'hidden')) e.style.setProperty('overflow', 'auto', 'important');
      if (st && (e.style.position === 'fixed' || st.position === 'fixed')) letGo(e, st);
    }
  }
  function trimOffscreenVideos(){
    if (!window.IntersectionObserver || !window.WeakSet) return;
    var seenV = new WeakSet();
    var io = new IntersectionObserver(function(es){
      for (var i = 0; i < es.length; i++) {
        var v = es[i].target;
        if (!es[i].isIntersecting) {
          if (document.fullscreenElement === v || (document.fullscreenElement && document.fullscreenElement.contains(v))) continue;
          v.preload = 'none';
          if (!v.paused) { try { v.pause(); } catch(e){} }
        }
      }
    }, { rootMargin: '100px 0px' });
    function track(v){ if (!seenV.has(v)) { seenV.add(v); io.observe(v); } }
    watch(function(nodes){
      var list;
      if (!nodes) {
        list = document.querySelectorAll('video');
        for (var a = 0; a < list.length; a++) track(list[a]);
        return;
      }
      for (var i = 0; i < nodes.length; i++) {
        var n = nodes[i];
        if (n.tagName === 'VIDEO') { track(n); continue; }
        if (n.querySelectorAll) {
          list = n.querySelectorAll('video');
          for (var j = 0; j < list.length; j++) track(list[j]);
        }
      }
    });
  }
  var SPONSOR = /^(Sponsored|Bersponsor|Disponsori|Patrocinado|Sponsoris\u00e9|Gesponsert|Promoted|Iklan|Ad|Ads|Anuncio|An\u00fancio|Publicit\u00e9|Anzeige|Konten bersponsor|Paid partnership ad)$/i;
  function isAd(p, spans, extra){
    for (var i = 0; i < spans.length && i < 60; i++) {
      var el = spans[i];
      var t = el.getAttribute('aria-label');
      if (!t && el.childElementCount === 0 && el.firstChild && el.firstChild.nodeType === 3) t = el.firstChild.nodeValue;
      if (!t) continue;
      t = t.trim();
      if (t.length > 0 && t.length <= 40 && (SPONSOR.test(t) || (extra && extra.test(t)))) return true;
    }
    // an ad's own way out goes through Meta's counter for ads
    return !!p.querySelector('a[href*="/ads/about"],a[href*="ad_id="],a[href*="utm_medium=paid"]');
  }
  var gone = [];
  function checkPost(p, extra){
    if (!p || p.__wrChecked) return;
    var spans = p.querySelectorAll('span, a, div[aria-label]');
    // a site puts the frame of a post first and its label later: looked at again while it still grows
    if (spans.length === p.__wrSize) return;
    p.__wrSize = spans.length; p.__wrLooks = (p.__wrLooks || 0) + 1;
    if (isAd(p, spans, extra)) { p.style.setProperty('display', 'none', 'important'); p.__wrChecked = true; gone.push(p); return; }
    if (p.__wrLooks > 8) p.__wrChecked = true;
  }
  // The frame of an ad that the site uses again for another post is shown again.
  function comeBack(extra){
    gone = gone.filter(function(p){
      if (p.isConnected === false) return false;
      var spans = p.querySelectorAll('span, a, div[aria-label]');
      if (!spans.length || isAd(p, spans, extra)) return true;
      p.style.removeProperty('display'); p.__wrChecked = false; p.__wrSize = spans.length; p.__wrLooks = 0;
      return false;
    });
  }
  function hidePosts(sel, extra, nodes){
    comeBack(extra);
    var list;
    if (!nodes) {
      list = document.querySelectorAll(sel);
      for (var k = 0; k < list.length; k++) checkPost(list[k], extra);
      return;
    }
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (n.matches && n.matches(sel)) checkPost(n, extra);
      else if (n.closest) { var in_ = n.closest(sel); if (in_) checkPost(in_, extra); }
      if (n.querySelectorAll) {
        list = n.querySelectorAll(sel);
        for (var j = 0; j < list.length; j++) checkPost(list[j], extra);
      }
    }
  }
"""

    private const val TWEAK_TIKTOK = """
  // Its page for phones has a menu and a finger of its own; what follows for the other one would lie over them.
  var PHONE = /\bMobile\b/.test(navigator.userAgent);
  css('[class*="AppDownload"],[class*="DivBottomBanner"],[class*="OpenAppButton"],[class*="DivGuideContainer"],[class*="DownloadBanner"],' +
      '[data-e2e="launch-popup"],[data-e2e="bottom-login"],tiktok-cookie-banner{display:none!important}' +
      (PHONE ? '[data-e2e="fyp-launch-popup"],[class*="DivOpenTikTokButton"]{display:none!important}' : 'html,body{overflow:auto!important}') +
      (ADS ? '[class*="DivAdBanner"],[data-e2e*="ad-"],div[class*="Sponsored"]{display:none!important}' : ''));
  // After some videos a swipe is turned into a press on a hidden link to the store ("onelink"): the swipe stays a swipe.
  function toStore(u){ return /^(https?:\/\/([\w-]+\.)*(onelink\.me|play\.google\.com|apps\.apple\.com)\/|intent:|market:|snssdk\d+:)/i.test(String(u || '')); }
  if (PHONE) {
    var press = HTMLAnchorElement.prototype.click, open_ = window.open;
    HTMLAnchorElement.prototype.click = function(){ if (!toStore(this.href)) return press.apply(this, arguments); };
    window.open = function(u){ return toStore(u) ? null : open_.apply(window, arguments); };
    addEventListener('click', function(e){ var a = e.target && e.target.closest && e.target.closest('a[href]'); if (a && toStore(a.href)) { e.preventDefault(); e.stopImmediatePropagation(); } }, true);
  }
  // Its log-in and its question for the birthday are for the person: they stay in sight as they are, with the page's own ways
  // out. A window that has its own button to close it, and asks nothing, is closed with that.
  function asked(){ return /birth|ulang tahun|tanggal lahir/i.test([].map.call(document.querySelectorAll('[role="dialog"]'), function(e){ return e.textContent; }).join(' ')) || !!document.querySelector('[role="dialog"] input'); }
  watch(function(){
    var close = document.querySelector('[data-e2e="modal-close-inner-button"],[data-e2e="modal-close-button"]');
    if (close && !asked()) close.click();
    // "Get the full app experience" has its own "Not now".
    var later = PHONE && document.querySelector('[data-e2e="fyp-launch-popup"] [data-e2e="bottom-cta-cancel-btn"]');
    if (later) later.click();
    if (document.querySelector('[role="dialog"],[class*="DivModalContainer"]')) return;
    if (!PHONE) unlockScroll();
    document.querySelectorAll('[class*="DivVideoContainer"], [class*="DivItemContainer"]').forEach(function(e){ e.style.removeProperty('pointer-events'); });
  });
  // Its page for a computer, laid out as on a phone: the video fills the screen, tabs above, a menu below, and a finger brings
  // the next one (the page itself listens only to a wheel and keys).
  function phone(){
    if (PHONE || !('ontouchstart' in window) || Math.min(screen.width, screen.height) > 700) return;
    css('html[data-w-phone] body{background:#000!important}' +
        'html[data-w-phone] [data-w-nav]{display:none!important}' +
        'html[data-w-phone] main{margin:0!important;min-width:0!important;width:100vw!important;max-width:100vw!important;padding-bottom:0!important}' +
        'html[data-w-phone]:not([data-w-feed]) main{padding-bottom:52px!important}' +
        'html[data-w-feed] main{position:fixed!important;top:0!important;left:0!important;height:calc(100% - 50px)!important;background:#000!important}' +
        'html[data-w-feed] [class*="anchoring-player-column"],html[data-w-feed] main>div:first-child{padding:0!important;width:100%!important;height:100%!important;max-width:none!important}' +
        'html[data-w-feed] #column-list-container{left:0!important;top:0!important;width:100%!important;height:100%!important;max-width:none!important;border-radius:0!important;touch-action:none!important}' +
        'html[data-w-feed] #column-list-container article,html[data-w-feed] #column-list-container article>div,html[data-w-feed] #column-list-container section{width:100%!important;max-width:none!important;border-radius:0!important}' +
        'html[data-w-feed] #column-list-container article{height:100%!important}' +
        'html[data-w-feed] [class*="anchoring-chrome-host"]{left:0!important;top:0!important;width:100%!important;height:100%!important;max-width:none!important;border-radius:0!important}' +
        'html[data-w-feed] [class*="anchoring-chrome-host"] [role="toolbar"]>*:first-child,html[data-w-feed] [class*="anchoring-chrome-host"] [role="toolbar"] button[aria-label^="Speed"],html[data-w-feed] [class*="anchoring-chrome-host"] [role="toolbar"] button[aria-label^="Kecepatan"],html[data-w-feed] [class*="anchoring-chrome-host"] [role="toolbar"] button[aria-label^="Caption"],html[data-w-feed] [class*="anchoring-chrome-host"] [role="toolbar"] button[aria-label^="Teks"]{visibility:hidden!important}' +
        'html[data-w-feed] [class*="anchoring-scroll-controls"]{opacity:0!important;pointer-events:none!important}' +
        '#w-low,#w-top{all:initial;position:fixed;left:0;right:0;z-index:90;display:none;font-family:sans-serif;color:#fff;-webkit-user-select:none;user-select:none}' +
        'html[data-w-phone] #w-low{display:flex;bottom:0;height:50px;background:#000;border-top:1px solid #222}' +
        'html[data-w-feed] #w-top{display:flex;top:0;height:48px;align-items:center;justify-content:center;background:linear-gradient(rgba(0,0,0,.45),transparent)}' +
        '#w-low button,#w-top button{all:unset;box-sizing:border-box;cursor:pointer;color:#fff;text-align:center;opacity:.65}#w-low button{flex:1;font-size:10px;padding-top:6px}' +
        '#w-top button{font-size:16px;font-weight:600;padding:12px 10px}#w-low button.on,#w-top button.on,#w-low .add,#w-top .find{opacity:1}#w-top button.on{text-decoration:underline;text-underline-offset:6px}' +
        '#w-low svg,#w-top svg{display:block;width:24px;height:24px;margin:0 auto 1px;fill:none;stroke:#fff;stroke-width:2;stroke-linecap:round;stroke-linejoin:round}#w-low .on svg{fill:#fff}' +
        '#w-low .add i{display:block;width:42px;height:28px;margin:3px auto 0;border-radius:8px;background:#fff;color:#000;font:bold 24px/27px sans-serif;box-shadow:-3px 0 #25f4ee,3px 0 #fe2c55}' +
        '#w-top .find{position:absolute;right:4px;top:0}#w-top input{all:unset;box-sizing:border-box;width:calc(100% - 24px);height:38px;padding:0 14px;border-radius:19px;background:rgba(40,40,40,.95);color:#fff;font-size:16px;-webkit-user-select:text;user-select:text}');
    var id = /^(id|ms|in)/i.test(navigator.language || ''), nav = function(n){ return document.querySelector('[data-e2e="nav-' + n + '"]'); };
    var go = function(names, path){ for (var i = 0; i < names.length; i++) { var a = nav(names[i]); if (a) { a.click(); return; } } location.href = path; };
    var pic = function(d){ return '<svg viewBox="0 0 24 24"><path d="' + d + '"/></svg>'; };
    var LOW = [
      [id ? 'Beranda' : 'Home', 'M3 11l9-8 9 8v10h-6v-6H9v6H3z', ['foryou'], '/foryou', /^\/(foryou|[a-z]{2}(-[A-Z]{2})?)?\/?${'$'}|^\/following/],
      [id ? 'Jelajah' : 'Explore', 'M12 2a10 10 0 100 20 10 10 0 000-20zM16 8l-2.5 5.5L8 16l2.5-5.5z', ['explore'], '/explore', /^\/explore/],
      ['+', '', ['upload'], '/tiktokstudio/upload', /^\/tiktokstudio/],
      [id ? 'Kotak masuk' : 'Inbox', 'M4 4h16v12H9l-5 4z', ['messages', 'activity'], '/messages', /^\/messages/],
      [id ? 'Profil' : 'Profile', 'M12 3a4.500 4.500 0 100 9 4.500 4.500 0 000-9zM4 21c0-9 16-9 16 0z', ['profile'], '/@', /^\/@[^\/]*\/?${'$'}/]];
    var low = document.createElement('div'), top = document.createElement('div'); low.id = 'w-low'; top.id = 'w-top';
    LOW.forEach(function(b){
      var e = document.createElement('button'); e.type = 'button'; e.setAttribute('aria-label', b[0] === '+' ? (id ? 'Unggah' : 'Upload') : b[0]);
      if (b[0] === '+') { e.className = 'add'; e.innerHTML = '<i>+</i>'; } else e.innerHTML = pic(b[1]) + b[0];
      e.onclick = function(){ go(b[2], b[3]); }; low.appendChild(e); b.push(e);
    });
    var tabs = [[id ? 'Mengikuti' : 'Following', 'following', '/following'], [id ? 'Untuk Anda' : 'For You', 'foryou', '/foryou']];
    tabs.forEach(function(t){ var e = document.createElement('button'); e.type = 'button'; e.textContent = t[0]; e.onclick = function(){ go([t[1]], t[2]); }; top.appendChild(e); t.push(e); });
    var find = document.createElement('button'); find.type = 'button'; find.className = 'find'; find.setAttribute('aria-label', id ? 'Cari' : 'Search'); find.innerHTML = pic('M10.500 4a6.500 6.500 0 100 13 6.500 6.500 0 000-13zM15.500 15.500L21 21');
    find.onclick = function(){
      var i = document.createElement('input'), kids = [].slice.call(top.childNodes); i.type = 'search'; i.placeholder = id ? 'Cari' : 'Search'; i.enterKeyHint = 'search';
      var back = function(){ if (i.parentNode) top.removeChild(i); kids.forEach(function(k){ k.style.display = ''; }); };
      kids.forEach(function(k){ k.style.display = 'none'; }); top.appendChild(i); i.focus(); i.onblur = function(){ setTimeout(back, 200); };
      i.onkeydown = function(e){ e.stopPropagation(); if (e.key === 'Enter' && i.value.trim()) location.href = '/search?q=' + encodeURIComponent(i.value.trim()); };
    };
    top.appendChild(find);
    var list = function(){ return document.getElementById('column-list-container'); };
    var shape = function(){
      if (!document.body) return;
      var root = document.documentElement, a = nav('foryou') || nav('explore'), m = document.querySelector('main');
      if (a && m && !m.contains(a)) { while (a.parentElement && !a.parentElement.contains(m)) a = a.parentElement; if (a !== document.body && !a.hasAttribute('data-w-nav')) a.setAttribute('data-w-nav', ''); }
      // (Explore has no "main": what is narrow, and holds the links, is the bar at the side)
      else if (a && !m && a.closest && !a.closest('[data-w-nav]')) { while (a.parentElement && a.parentElement !== document.body && a.parentElement.offsetWidth < window.innerWidth / 2) a = a.parentElement; if (a.offsetWidth && a.offsetWidth < window.innerWidth / 2) a.setAttribute('data-w-nav', ''); }
      if (low.parentNode !== document.body) { document.body.appendChild(low); document.body.appendChild(top); }
      if (!root.hasAttribute('data-w-phone')) root.setAttribute('data-w-phone', '');
      var l = list(); if (!!l !== root.hasAttribute('data-w-feed')) { if (l) root.setAttribute('data-w-feed', ''); else root.removeAttribute('data-w-feed'); window.dispatchEvent(new Event('resize')); }
      LOW.forEach(function(b){ b[5].classList.toggle('on', b[4].test(location.pathname)); });
      var f = /^\/following/.test(location.pathname); tabs[0][3].classList.toggle('on', f); tabs[1][3].classList.toggle('on', !f);
    };
    // a finger that goes up or down over the feed
    var from = null;
    var step = function(down){
      var b = document.querySelector('[data-e2e="feed-navigation-' + (down ? 'next' : 'prev') + '"]'); if (b && b.tagName !== 'BUTTON') b = b.querySelector('button') || b;
      if (b && !b.disabled) { b.click(); return; }
      var k = down ? 'ArrowDown' : 'ArrowUp', e = new KeyboardEvent('keydown', {key: k, code: k, keyCode: down ? 40 : 38, which: down ? 40 : 38, bubbles: true, cancelable: true}); (document.activeElement || document.body).dispatchEvent(e);
    };
    document.addEventListener('touchstart', function(e){
      var t = e.touches[0], n = e.target, l = list(); from = null;
      if (!l || e.touches.length !== 1 || !n.closest || !n.closest('main') || n.closest('[role="slider"],input,textarea')) return;
      // a comment list or a long caption scrolls by itself
      for (var p = n; p && p !== l && p.tagName !== 'MAIN'; p = p.parentElement) if (p.scrollHeight > p.clientHeight + 4 && /auto|scroll/.test(getComputedStyle(p).overflowY)) return;
      from = {x: t.clientX, y: t.clientY, at: Date.now()};
    }, {capture: true, passive: true});
    document.addEventListener('touchmove', function(e){ if (from && e.cancelable && Math.abs(e.touches[0].clientY - from.y) > 8) e.preventDefault(); }, {capture: true, passive: false});
    document.addEventListener('touchend', function(e){
      if (!from) return; var t = e.changedTouches[0], y = t.clientY - from.y, x = t.clientX - from.x, fast = Date.now() - from.at < 300; from = null;
      if (Math.abs(y) < (fast ? 30 : 70) || Math.abs(y) < Math.abs(x) * 1.2) return;
      step(y < 0);
    }, {capture: true, passive: true});
    shape(); watch(shape);
  }
  // Its start page leads to Explore for who has no account: to the videos, as the app does.
  if (!PHONE && location.pathname === '/' && 'ontouchstart' in window && Math.min(screen.width, screen.height) <= 700) location.replace('/foryou' + location.search);
  else phone();
"""

    private const val TWEAK_FACEBOOK = """
  css('[data-sigil="m-open-app-banner"],#header-notices,[data-testid="msite-open-app-banner"]{display:none!important}*,*::before,*::after{animation-duration:.01ms!important;animation-delay:0s!important;animation-iteration-count:1!important}' + QUIET);
  trimOffscreenVideos();
  if (ADS) watch(function(nodes){ hidePosts('article, div[data-tracking-duration-id], div[data-focusable="true"][role="article"]', /^(Suggested for you|Disarankan untuk Anda|Saran untuk Anda)$/i, nodes); });
"""

    private const val TWEAK_REDDIT = """
  css('shreddit-ad-post,shreddit-comments-page-ad,[data-promoted="true"],.promotedlink,.promoted,ad-slot,faceplate-tracker[noun="ad"],' +
      'xpromo-nsfw-blocking-container,xpromo-app-selector,[bundlename*="xpromo"],#xpromo-bottom-sheet,.XPromoPopup,.XPromoBottomBar{display:none!important}html,body{overflow:auto!important}');
  watch(function(){
    unlockScroll();
    var list = document.querySelectorAll('[blurred],shreddit-blurred-container');
    for (var i = 0; i < list.length; i++) list[i].removeAttribute('blurred');
    if (ADS) {
      var ads = document.querySelectorAll('shreddit-post[promoted]');
      for (var j = 0; j < ads.length; j++) ads[j].style.setProperty('display', 'none', 'important');
    }
  });
"""

    private const val TWEAK_INSTAGRAM = """
  // The feed thrown to its beginning in one go, on the same page and without a tap: back to where the person was.
  var wasY = 0, wasAt = '', tapped = 0, brought = 0;
  addEventListener('click', function(){ tapped = Date.now(); }, true);
  addEventListener('popstate', function(){ tapped = Date.now(); });
  addEventListener('scroll', function(){
    if (!document.body || getComputedStyle(document.body).position === 'fixed') return;
    var y = window.pageYOffset, now = Date.now(), h = window.innerHeight;
    if (y < 5 && wasY > h * 1.5 && wasAt === location.href && now - tapped > 1500 && now - brought > 2000 && document.documentElement.scrollHeight > wasY + h * 0.5) {
      brought = now; window.scrollTo(0, wasY); return;
    }
    wasY = y; wasAt = location.href;
  }, {passive: true});
  css('a[href*="play.google.com"]{display:none!important}*,*::before,*::after{animation-duration:.01ms!important;animation-delay:0s!important;animation-iteration-count:1!important}' + QUIET);
  var APP_LINK = 'a[href*="apps.apple.com"],a[href*="play.google.com"]';
  // Its "open the app" question stands over a post that it blurs and fades. Answered with "not now" it clears that itself;
  // only hidden, the post stayed white.
  var NOT_NOW = /^(not now|close|dismiss|continue on web|stay on web|lain kali|nanti saja|jangan sekarang|tidak sekarang|tutup|lanjutkan di web|tetap di web)$/i;
  function leaveAppDialog(d){
    var l = d.querySelectorAll('button,[role="button"],a:not([href])');
    for (var i = 0; i < l.length; i++) {
      var icon = l[i].querySelector('[aria-label]');
      var t = l[i].getAttribute('aria-label') || (l[i].textContent || '').trim() || (icon && icon.getAttribute('aria-label')) || '';
      if (NOT_NOW.test(t)) { l[i].click(); break; }
    }
    setTimeout(clearPost, 300); setTimeout(clearPost, 1200); setTimeout(unlockScroll, 1300);
  }
  function clearEl(e){
    var f = getComputedStyle(e).filter;
    if (!f || f.indexOf('blur(') < 0 || f.indexOf('blur(0') >= 0) return;
    e.style.setProperty('filter', 'none', 'important');
    e.style.setProperty('opacity', '1', 'important');
    e.style.setProperty('pointer-events', 'auto', 'important');
  }
  function clearPost(nodes){
    var seen = typeof Set === 'function' ? new Set() : [];
    function has(e){ return seen.has ? seen.has(e) : seen.indexOf(e) >= 0; }
    function check(e){
      if (!e || e.nodeType !== 1 || e === document.documentElement || has(e)) return;
      if (seen.add) seen.add(e); else seen.push(e);
      clearEl(e);
    }
    var from = document.querySelectorAll('article header,article,main,main video,main header');
    for (var i = 0; i < from.length && i < 12; i++) {
      for (var e = from[i]; e && e !== document.documentElement; e = e.parentElement) {
        if (has(e)) break;
        check(e);
      }
    }
    if (nodes) {
      for (var k = 0; k < nodes.length; k++) {
        var n = nodes[k];
        if (!n || n.nodeType !== 1) continue;
        check(n);
        if (n.querySelectorAll) {
          var sub = n.querySelectorAll('div,section,img,video');
          for (var m = 0; m < sub.length && m < 300; m++) check(sub[m]);
        }
      }
    } else {
      var all = document.querySelectorAll('article div,article section,article img,article video,main img,main video,main [style*="blur"]');
      for (var j = 0; j < all.length && j < 400; j++) check(all[j]);
    }
  }
  addEventListener('click', function(){ setTimeout(clearPost, 900); }, true);
  // The grey button at the top right that leads to Instagram's own app: only there, not a word in a post.
  var TOP_APP = /^(worst|use app|use the app|open app|open in app|get app|get the app|buka aplikasi|gunakan aplikasi|pakai aplikasi)$/i;
  function hideTopButton(nodes){
    for (var i = 0; i < nodes.length; i++) {
      var l = nodes[i] && nodes[i].querySelectorAll ? nodes[i].querySelectorAll('button,a,[role="button"]') : [];
      for (var j = -1; j < l.length && j < 200; j++) {
        var b = j < 0 ? nodes[i] : l[j];
        if (!b || !b.matches || !b.matches('button,a,[role="button"]') || !TOP_APP.test((b.textContent || '').trim())) continue;
        var r = b.getBoundingClientRect();
        if (r.width && r.top < 90 && r.right > window.innerWidth * 0.75) b.style.setProperty('display', 'none', 'important');
      }
    }
  }
  // The small "Auto" / "Worst" switch for the quality of videos lies over the heart at the top right, on every page and
  // wherever it hangs in the document: looked for where it is seen. Wrappli keeps videos small itself.
  function hideQuality(){
    if (!document.elementsFromPoint) return;
    [[0.94, 40], [0.86, 50], [0.86, 24]].forEach(function(p){
      document.elementsFromPoint(window.innerWidth * p[0], p[1]).forEach(function(e){
        if (e === document.body || e === document.documentElement) return;
        if (!/^(auto|worst)$/i.test(((e.shadowRoot || e).textContent || '').trim())) return;
        if (e.offsetWidth > window.innerWidth * 0.5 || e.offsetHeight > 100) return;
        e.style.setProperty('display', 'none', 'important');
      });
    });
  }
  // The same question without a link to a store, in a sheet of its own: closed by its own button, or left alone.
  var APP_TEXT = /(instagram app|aplikasi instagram|(in|on|use|open|get|install) the app|open in app|(di|buka|gunakan|dapatkan|instal) aplikasi)/i;
  function leaveAppSheet(nodes){
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (!n || !n.isConnected || !n.closest) continue;
      var t = n.textContent || '';
      if (t.length > 600 || !APP_TEXT.test(t) || n.querySelector('article,video,input,textarea')) continue;
      for (var e = n; e && e !== document.body && e !== document.documentElement; e = e.parentElement) {
        if (e.__wrDlg) break;
        if ((e.textContent || '').length > 600) break;
        if (e.getAttribute('role') === 'dialog' || getComputedStyle(e).position === 'fixed') { e.__wrDlg = true; leaveAppDialog(e); break; }
      }
    }
  }
  // A story or a video that a friend sent stands in a frame as wide as 9/16 of its height: a black bar was left beside it,
  // and its buttons, laid out for the whole screen, were cut off.
  function fitViewer(){
    var w = window.innerWidth, h = window.innerHeight;
    if (w > 600 || h < w || !document.elementsFromPoint) return;
    var e = document.elementsFromPoint(w * 0.4, h * 0.45)[0];
    for (; e && e !== document.body && e !== document.documentElement; e = e.parentElement) {
      var r = e.getBoundingClientRect();
      if (r.left > 2 || r.left < -2 || r.top > 60 || r.height < h * 0.6 || r.width < w * 0.7 || r.width > w * 0.985) continue;
      e.style.setProperty('width', '100vw', 'important');
      e.style.setProperty('max-width', 'none', 'important');
      if (e.tagName === 'VIDEO' || e.tagName === 'IMG') e.style.setProperty('object-fit', 'cover', 'important');
    }
  }
  function lookAgain(){ hideQuality(); fitViewer(); }
  [400, 1500, 4000].forEach(function(t){ setTimeout(lookAgain, t); });
  addEventListener('click', function(){ setTimeout(lookAgain, 400); setTimeout(lookAgain, 1500); }, true);
  addEventListener('playing', function(){ setTimeout(lookAgain, 100); }, true);
  addEventListener('resize', function(){ setTimeout(lookAgain, 300); });
  function checkAppDialog(d){
    if (!d || d.__wrDlg) return;
    if (d.querySelector && d.querySelector(APP_LINK)) {
      d.style.setProperty('display', 'none', 'important');
      d.__wrDlg = true;
      leaveAppDialog(d);
    }
  }
  function hideAppDialogs(nodes){
    var list;
    if (!nodes) {
      list = document.querySelectorAll('[role="dialog"]');
      for (var k = 0; k < list.length; k++) checkAppDialog(list[k]);
      return;
    }
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (n.matches && n.matches('[role="dialog"]')) { checkAppDialog(n); continue; }
      if (n.closest) {
        var parentDlg = n.closest('[role="dialog"]');
        if (parentDlg && !parentDlg.__wrDlg && ((n.matches && n.matches(APP_LINK)) || (n.querySelector && n.querySelector(APP_LINK)))) {
          parentDlg.style.setProperty('display', 'none', 'important');
          parentDlg.__wrDlg = true;
          leaveAppDialog(parentDlg);
          continue;
        }
      }
      if (n.querySelectorAll) {
        list = n.querySelectorAll('[role="dialog"]');
        for (var j = 0; j < list.length; j++) checkAppDialog(list[j]);
      }
    }
  }
  watch(function(nodes){
    unlockScroll();
    hideAppDialogs(nodes);
    clearPost(nodes);
    hideTopButton(nodes || [document.body || document.documentElement]);
    if (nodes) leaveAppSheet(nodes);
    lookAgain();
    if (ADS) hidePosts('article', /^(Suggested for you|Disarankan untuk Anda|Suggested posts|Postingan yang disarankan)$/i, nodes);
  });
"""
}
