package net.wzmn.wrappli.shell

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.WeakHashMap

/**
 * Lighter and kinder to the battery, and pages from the cache when offline:
 *
 * - YouTube plays H.264 (avc1), which almost every phone decodes in hardware, not VP9 or AV1,
 *   which many (most on Android 9) decode on the CPU; and no 60 fps.
 * - On mobile data (a metered network), YouTube offers nothing above 720p.
 * - In Android's battery saver, pages run without animations and transitions.
 * - Without a connection, pages and their files come from the cache (whatever the site said
 *   about their age); with it back, from the network again.
 */
object Efficiency {
    private val ytScripts = WeakHashMap<WebView, ScriptHandler>()
    private val saverScripts = WeakHashMap<WebView, ScriptHandler>()
    private val saver2 = WeakHashMap<WebView, ScriptHandler>()
    private val YT = setOf("https://youtube.com", "https://*.youtube.com")

    fun metered(ctx: Context): Boolean =
        (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    fun powerSave(ctx: Context): Boolean =
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode

    fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let(cm::getNetworkCapabilities) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Scripts for [w]'s pages from their start; again when the network or battery saver changed. */
    fun install(w: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val ctx = w.context
        ytScripts.remove(w)?.remove()
        saverScripts.remove(w)?.remove()
        runCatching { ytScripts[w] = WebViewCompat.addDocumentStartJavaScript(w, youTube(metered(ctx)), YT) }
        // On mobile data, other sites' streaming video too (those that ask the browser by size).
        if (metered(ctx)) runCatching { saverScripts[w] = WebViewCompat.addDocumentStartJavaScript(w, CAP_480, setOf("*")) }
        saver2.remove(w)?.remove()
        if (powerSave(ctx)) runCatching { saver2[w] = WebViewCompat.addDocumentStartJavaScript(w, SAVER, setOf("*")) }
        applyCacheMode(w, online(ctx))
    }

    fun applyCacheMode(w: WebView, online: Boolean) {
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
            override fun onLost(network: Network) { update() }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { update() }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
        update()
        return { runCatching { cm.unregisterNetworkCallback(cb) } }
    }

    private fun youTube(metered: Boolean) = """
(function(){
  if (window.__wrappliYtCodec) return; window.__wrappliYtCodec = true;
  var METERED = $metered, MAX = METERED ? 480 : 0;
  // On mobile data: each video starts at 360p; 480p is the most that can be chosen.
  if (METERED) {
    try {
      var now = Date.now();
      localStorage.setItem('yt-player-quality', JSON.stringify({ data: JSON.stringify({ quality: 360, previousQuality: 360 }), expiration: now + 2592000000, creation: now }));
    } catch(e){}
    var setFor = '';
    document.addEventListener('loadeddata', function(e){
      if (!(e.target instanceof HTMLVideoElement)) return;
      var id = (location.search.match(/[?&]v=([^&]+)/) || location.pathname.match(/shorts\/([^/?]+)/) || [])[1] || location.href;
      if (id === setFor) return; setFor = id;
      var p = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
      try { if (p && p.setPlaybackQualityRange) p.setPlaybackQualityRange('medium', 'large'); if (p && p.setPlaybackQuality) p.setPlaybackQuality('medium'); } catch(e2){}
    }, true);
  }
  function bad(t){
    if (typeof t !== 'string') return false;
    if (/vp0?9|av01|av1/i.test(t)) return true;
    var fr = /framerate=(\d+)/.exec(t); if (fr && +fr[1] > 30) return true;
    var h = /height=(\d+)/.exec(t); if (MAX && h && +h[1] > MAX) return true;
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
      if (v && (bad(v.contentType) || (v.framerate > 30) || (MAX && v.height > MAX)))
        return Promise.resolve({ supported: false, smooth: false, powerEfficient: false });
      return d(c);
    };
  }
})();
""".trimIndent()

    private val CAP_480 = """
(function(){
  if (window.__wrappliCap || /(^|\.)youtube\.com${'$'}/.test(location.hostname)) return; window.__wrappliCap = true;
  function big(t){ var h = /height=(\d+)/.exec(t || ''); return h && +h[1] > 480; }
  var MS = window.MediaSource;
  if (MS && MS.isTypeSupported) { var o = MS.isTypeSupported.bind(MS); MS.isTypeSupported = function(t){ return big(t) ? false : o(t); }; }
  var mc = navigator.mediaCapabilities;
  if (mc && mc.decodingInfo) { var d = mc.decodingInfo.bind(mc); mc.decodingInfo = function(c){ return (c && c.video && c.video.height > 480) ? Promise.resolve({ supported: false, smooth: false, powerEfficient: false }) : d(c); }; }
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
