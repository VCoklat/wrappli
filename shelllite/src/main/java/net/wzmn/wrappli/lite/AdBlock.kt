package net.wzmn.wrappli.lite

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/** Simple ad blocking: well-known ad and tracking hosts, and YouTube's own ads. */
object AdBlock {
    private val HOSTS = setOf(
        "doubleclick.net", "googleadservices.com", "googlesyndication.com", "googletagservices.com",
        "imasdk.googleapis.com", "adservice.google.com", "google-analytics.com", "googletagmanager.com",
        "amazon-adsystem.com", "adnxs.com", "adsrvr.org", "criteo.com", "criteo.net", "taboola.com",
        "outbrain.com", "pubmatic.com", "rubiconproject.com", "openx.net", "scorecardresearch.com",
        "moatads.com", "popads.net", "propellerads.com", "exoclick.com", "mgid.com", "connect.facebook.net",
    )

    fun blocks(request: WebResourceRequest, ownHost: Boolean): Boolean {
        if (request.isForMainFrame) return false
        val host = request.url.host?.lowercase() ?: return false
        if (host == "youtube.com" || host.endsWith(".youtube.com")) {
            val path = request.url.path.orEmpty()
            return path.startsWith("/pagead/") || path.startsWith("/api/stats/ads") || path.startsWith("/ptracking") ||
                path.contains("get_midroll_info") || path.startsWith("/youtubei/v1/log_event")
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

    fun empty() = WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))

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
  var muted = false, wasMuted = false;
  setInterval(function(){
    var p = document.querySelector('.html5-video-player, #movie_player');
    var v = document.querySelector('video');
    if (!v) return;
    if (p && (p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting'))) {
      if (!muted) { muted = true; wasMuted = v.muted; v.muted = true; }
      if (isFinite(v.duration) && v.duration > 0) { try { v.currentTime = v.duration - 0.05; } catch(e){} }
      var skip = document.querySelectorAll('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');
      for (var i = 0; i < skip.length; i++) { try { skip[i].click(); } catch(e){} }
    } else if (muted) {
      muted = false; v.muted = wasMuted;
    }
  }, 700);
})();
"""
}
