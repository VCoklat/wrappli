package net.wzmn.wrappli.lite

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

    fun blocks(request: WebResourceRequest, pageHost: String?, ownHost: Boolean): Boolean {
        if (request.isForMainFrame) return false
        if (managerOff) return false
        val host = request.url.host?.lowercase() ?: return false
        if (host == "youtube.com" || host.endsWith(".youtube.com")) {
            val path = request.url.path.orEmpty()
            if (path.startsWith("/pagead/") || path.startsWith("/api/stats/ads") || path.startsWith("/ptracking") ||
                path.contains("get_midroll_info") || path.startsWith("/youtubei/v1/log_event")
            ) return true
        }
        val lists = managerLists
        if (lists != null) {
            val url = request.url.toString()
            if (url.startsWith("http") && lists.blocks(url, host, pageHost, AdRules.kindsOf(request.requestHeaders?.get("Accept")))) {
                return true
            }
            // What the lists let through (an exception, a site of their own) stays let through.
            if (lists.complete) return false
        }
        if (ownHost) return false
        var at = host
        while (true) {
            if (at in HOSTS) return true
            val dot = at.indexOf('.')
            if (dot < 0) return false
            at = at.substring(dot + 1)
        }
    }

    /** Optional font and heavy third-party embed blocking (honors `blockFonts` and `blockHeavyScripts`). */
    fun blocksExtra(request: WebResourceRequest, pageHost: String?, blockFonts: Boolean, blockHeavy: Boolean): Boolean {
        if (request.isForMainFrame || (!blockFonts && !blockHeavy)) return false
        val url = request.url
        val host = url.host?.lowercase() ?: return false
        val path = url.path.orEmpty()
        if (blockFonts && !ICON_FONT.containsMatchIn(url.toString()) &&
            (FONT_EXT.containsMatchIn(path) || (host in FONT_HOSTS && !path.contains("icon", true)))
        ) return true
        if (blockHeavy) {
            // The short list first: whose page it is only matters for a file that is on it.
            val hp = host + path
            if (HEAVY_EMBEDS.any { h -> if ('/' in h) hp.startsWith(h) else host == h || host.endsWith(".$h") } &&
                (pageHost == null || AdFilters.registrable(pageHost.lowercase()) != AdFilters.registrable(host))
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

    /** ES5 site tweaks for TikTok, Facebook, Reddit, and Instagram (without CSS `:has`). */
    fun siteTweakScript(host: String?, ads: Boolean): String? {
        val h = host?.lowercase() ?: return null
        val body = when {
            h == "tiktok.com" || h.endsWith(".tiktok.com") -> TWEAK_TIKTOK
            h == "facebook.com" || h.endsWith(".facebook.com") -> TWEAK_FACEBOOK
            h == "reddit.com" || h.endsWith(".reddit.com") -> TWEAK_REDDIT
            h == "instagram.com" || h.endsWith(".instagram.com") -> TWEAK_INSTAGRAM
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
  function prune(o){
    if (!o || typeof o !== 'object') return o;
    try {
      for (var i = 0; i < KEYS.length; i++) if (KEYS[i] in o) delete o[KEYS[i]];
      if (o.playerResponse) prune(o.playerResponse);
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
  var muted = false, wasMuted = false, retry = 0, player = null, playerWatch = null, finder = null, pending = 0;
  function find(){ return document.getElementById('movie_player') || document.querySelector('.html5-video-player'); }
  function tick(){
    var p = player && document.contains(player) ? player : find();
    var v = (p && p.querySelector('video')) || document.querySelector('video');
    if (v && p && (p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting'))) {
      if (!muted) { muted = true; wasMuted = v.muted; v.muted = true; }
      if (isFinite(v.duration) && v.duration > 0) { try { v.currentTime = v.duration - 0.05; } catch(e){} }
      var skip = document.querySelectorAll('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');
      for (var i = 0; i < skip.length; i++) { try { skip[i].click(); } catch(e){} }
      if (!retry) retry = setInterval(tick, 700);
    } else {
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
    if (!p && !finder) {
      finder = new MutationObserver(later);
      finder.observe(document.documentElement, { childList: true, subtree: true });
    }
    tick();
  }
  function later(){ if (!pending) pending = setTimeout(attach, 200); }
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

    /** Lightweight ES5 data/battery saver: lazy images + no autoplay video on metered networks. */
    const val SAVER_SCRIPT = """
(function(){
  if (window.__wrappliLiteSaver) return; window.__wrappliLiteSaver = true;
  function mark(){
    var imgs = document.querySelectorAll('img:not([loading])');
    for (var i = 0; i < imgs.length; i++) { imgs[i].setAttribute('loading', 'lazy'); imgs[i].setAttribute('decoding', 'async'); }
    var vids = document.querySelectorAll('video:not([data-wr-s])');
    for (var j = 0; j < vids.length; j++) { vids[j].setAttribute('data-wr-s', '1'); vids[j].preload = 'none'; vids[j].autoplay = false; }
  }
  mark();
  if (window.MutationObserver) {
    var pending = false;
    new MutationObserver(function(){
      if (pending) return; pending = true;
      setTimeout(function(){ pending = false; mark(); }, 250);
    }).observe(document.documentElement, { childList: true, subtree: true });
  }
})();
"""

    /** ES5 CSS dark mode for light sites when `darkenSites` is enabled (preserves images/video). */
    const val DARKEN_SCRIPT = """
(function(){
  if (document.getElementById('__wr_dark')) return;
  var s = document.createElement('style'); s.id = '__wr_dark';
  s.textContent = 'html{filter:invert(90%) hue-rotate(180deg)!important;background:#111!important}'
    + 'img,video,picture,canvas,svg,iframe{filter:invert(100%) hue-rotate(180deg)!important}';
  (document.head || document.documentElement).appendChild(s);
})();
"""

    private const val TWEAK_COMMON = """
(function(){
  if (window.top !== window || window.__wrappliTweaks) return; window.__wrappliTweaks = true;
  var ADS = __ADS__;
  function css(t){ var s = document.createElement('style'); s.textContent = t; (document.head || document.documentElement).appendChild(s); }
  function watch(f){
    var pending = false;
    function run(){ pending = false; f(); }
    f();
    if (window.MutationObserver) {
      new MutationObserver(function(){ if (pending) return; pending = true; setTimeout(run, 250); })
        .observe(document.body || document.documentElement, { childList: true, subtree: true });
    }
  }
  function unlockScroll(){
    var els = [document.documentElement, document.body];
    for (var i = 0; i < els.length; i++) {
      if (els[i]) { els[i].style.setProperty('overflow', 'auto', 'important'); els[i].style.removeProperty('position'); }
    }
  }
  var SPONSOR = /^(Sponsored|Bersponsor|Disponsori|Patrocinado|Sponsoris\u00e9|Gesponsert|Promoted|Iklan)$/i;
  function hidePosts(sel, extra){
    var list = document.querySelectorAll(sel);
    for (var k = 0; k < list.length; k++) {
      var p = list[k]; if (p.__wrChecked) continue;
      var spans = p.querySelectorAll('span, a, div[aria-label]');
      for (var i = 0; i < spans.length && i < 80; i++) {
        var t = (spans[i].textContent || spans[i].getAttribute('aria-label') || '').trim();
        if (SPONSOR.test(t) || (extra && extra.test(t))) { p.style.setProperty('display', 'none', 'important'); break; }
      }
      p.__wrChecked = true;
    }
  }
"""

    private const val TWEAK_TIKTOK = """
  css('[class*="DivModalContainer"],[class*="ModalMask"],[id*="login-modal"],[class*="LoginModal"],[class*="DivLoginContainer"],' +
      '[class*="AppDownload"],[class*="DivBottomBanner"],[class*="OpenAppButton"],[class*="DivGuideContainer"],[class*="DownloadBanner"],' +
      '[data-e2e="launch-popup"],[data-e2e="bottom-login"],tiktok-cookie-banner{display:none!important}html,body{overflow:auto!important}' +
      (ADS ? '[class*="DivAdBanner"],[data-e2e*="ad-"],div[class*="Sponsored"]{display:none!important}' : ''));
  watch(function(){
    var close = document.querySelector('[data-e2e="modal-close-inner-button"],[data-e2e="modal-close-button"]'); if (close) close.click();
    unlockScroll();
  });
"""

    private const val TWEAK_FACEBOOK = """
  css('[data-sigil="m-open-app-banner"],#header-notices,[data-testid="msite-open-app-banner"]{display:none!important}*{animation:none!important;transition:none!important}');
  if (ADS) watch(function(){ hidePosts('article, div[data-tracking-duration-id], div[data-focusable="true"][role="article"]', /^(Suggested for you|Disarankan untuk Anda|Saran untuk Anda)$/i); });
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
  css('a[href="/reels/"],a[href^="/reels"],a[href*="play.google.com"]{display:none!important}*{animation:none!important;transition:none!important}');
  watch(function(){
    unlockScroll();
    if (ADS) hidePosts('article', /^(Suggested for you|Disarankan untuk Anda|Suggested posts|Postingan yang disarankan)$/i);
  });
"""
}
