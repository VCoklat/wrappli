package net.wzmn.wrappli.shell

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.WeakHashMap

/**
 * YouTube's own ads, which filter lists alone do not stop (they come from youtube.com itself):
 * part of "Block ads", on youtube.com, m.youtube.com and music.youtube.com.
 *
 * - the player's answer is cleaned before the page reads it (adPlacements, playerAds, adSlots),
 *   so most video ads are never scheduled;
 * - an ad that still plays is muted, run to its end and skipped;
 * - ad cards in the feed, search and under the video are hidden;
 * - ad and ad-tracking requests are refused.
 */
object YouTubeAds {
    private val scripts = WeakHashMap<WebView, ScriptHandler>()
    private val ORIGINS = setOf("https://youtube.com", "https://*.youtube.com")

    private fun isYouTube(host: String) = host == "youtube.com" || host.endsWith(".youtube.com")

    /** Call from `shouldInterceptRequest`, like [AdBlocker.intercept]. */
    fun intercept(request: WebResourceRequest, on: Boolean): WebResourceResponse? {
        if (!on || request.isForMainFrame) return null
        val host = request.url.host?.lowercase() ?: return null
        val path = request.url.path ?: ""
        val blocked = when {
            host.endsWith("doubleclick.net") || host.endsWith("googleadservices.com") ||
                host.endsWith("googlesyndication.com") || host == "imasdk.googleapis.com" -> true
            isYouTube(host) -> path.startsWith("/pagead/") || path.startsWith("/api/stats/ads") ||
                path.startsWith("/ptracking") || path.contains("get_midroll_info") || path.startsWith("/youtubei/v1/log_event")
            else -> false
        }
        if (!blocked) return null
        return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    fun install(w: WebView, on: Boolean) {
        scripts.remove(w)?.remove()
        if (!on || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching { scripts[w] = WebViewCompat.addDocumentStartJavaScript(w, SCRIPT, ORIGINS) }
    }

    private val SCRIPT = """
(function(){
  if (window.__wrappliYtAds) return; window.__wrappliYtAds = true;
  var KEYS = ['adPlacements','playerAds','adSlots','adBreakHeartbeatParams'];
  function prune(o){
    if (!o || typeof o !== 'object') return o;
    try {
      KEYS.forEach(function(k){ if (k in o) delete o[k]; });
      if (o.playerResponse) prune(o.playerResponse);
      if (Array.isArray(o)) o.forEach(prune);
    } catch(e){}
    return o;
  }
  // The player's answer, however it arrives: inline (ytInitialPlayerResponse), JSON.parse or fetch.
  var _parse = JSON.parse;
  JSON.parse = function(){ return prune(_parse.apply(this, arguments)); };
  var _json = Response.prototype.json;
  Response.prototype.json = function(){ return _json.apply(this, arguments).then(prune); };
  var held;
  try {
    Object.defineProperty(window, 'ytInitialPlayerResponse', {
      configurable: true, get: function(){ return held; }, set: function(v){ held = prune(v); }
    });
  } catch(e){}

  var css = [
    'ytd-ad-slot-renderer','ytd-in-feed-ad-layout-renderer','ytd-banner-promo-renderer','ytd-statement-banner-renderer',
    'ytd-promoted-sparkles-web-renderer','ytd-promoted-video-renderer','ytd-display-ad-renderer','ytd-compact-promoted-video-renderer',
    'ytd-merch-shelf-renderer','ytd-player-legacy-desktop-watch-ads-renderer','#player-ads','#masthead-ad',
    'ytm-promoted-sparkles-web-renderer','ytm-promoted-video-renderer','ytm-companion-ad-renderer','ytm-statement-banner-renderer',
    'ad-slot-renderer','ytm-ad-slot-renderer','ytm-paid-content-overlay-renderer',
    '.ytp-ad-overlay-container','.ytp-ad-message-container','.ytp-suggested-action','.ytp-paid-content-overlay',
    'ytd-rich-item-renderer:has(ytd-ad-slot-renderer)','ytm-rich-item-renderer:has(ad-slot-renderer)'
  ].join(',') + '{display:none!important}';
  function addStyle(){
    if (document.querySelector('style[data-wrappli-yt]')) return;
    var st = document.createElement('style'); st.setAttribute('data-wrappli-yt',''); st.textContent = css;
    (document.head || document.documentElement).appendChild(st);
  }

  // An ad that still plays: muted, run to its end, skipped.
  var SKIP = '.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button,.ytp-ad-skip-button-container button,button[class*="skip-ad"]';
  var muted = false, wasMuted = false;
  function tick(){
    var p = document.querySelector('.html5-video-player, #movie_player');
    var v = document.querySelector('video');
    var ad = p && (p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting'));
    if (ad && v) {
      if (!muted) { muted = true; wasMuted = v.muted; v.muted = true; }
      if (isFinite(v.duration) && v.duration > 0) { try { v.currentTime = v.duration - 0.05; } catch(e){} }
      try { v.playbackRate = 16; } catch(e){}
      document.querySelectorAll(SKIP).forEach(function(b){ try { b.click(); } catch(e){} });
    } else if (muted && v) {
      muted = false; v.muted = wasMuted; try { v.playbackRate = 1; } catch(e){}
    }
  }
  function start(){
    addStyle();
    var pending = false;
    new MutationObserver(function(){
      if (pending) return; pending = true;
      requestAnimationFrame(function(){ pending = false; tick(); });
    }).observe(document.documentElement, { subtree: true, attributes: true, attributeFilter: ['class'], childList: true });
    tick();
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
})();
""".trimIndent()
}
