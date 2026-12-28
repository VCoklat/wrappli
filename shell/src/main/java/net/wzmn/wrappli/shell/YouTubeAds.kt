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

    private fun matchesHost(host: String, domain: String) = host == domain || host.endsWith(".$domain")
    private fun isYouTube(host: String) = matchesHost(host, "youtube.com")

    /** Call from `shouldInterceptRequest`, like [AdBlocker.intercept]. */
    fun intercept(
        request: WebResourceRequest,
        on: Boolean,
        host: String? = request.url.host?.lowercase(),
        path: String = request.url.path.orEmpty(),
    ): WebResourceResponse? {
        if (!on || request.isForMainFrame) return null
        val h = host ?: return null
        val blocked = when {
            matchesHost(h, "doubleclick.net") || matchesHost(h, "googleadservices.com") ||
                matchesHost(h, "googlesyndication.com") || h == "imasdk.googleapis.com" -> true
            isYouTube(h) -> path.startsWith("/pagead/") || path.startsWith("/api/stats/ads") ||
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
      if (Array.isArray(o)) {
        if (o.length <= 50) for (var i = 0; i < o.length; i++) prune(o[i]);
        return o;
      }
      for (var j = 0; j < KEYS.length; j++) if (KEYS[j] in o) delete o[KEYS[j]];
      if (o.playerResponse) prune(o.playerResponse);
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
  var playerObs = null, findObs = null, watchedPlayer = null, pending = false, attachTimer = 0;
  function tick(){
    var p = (watchedPlayer && document.contains(watchedPlayer)) ? watchedPlayer : (document.getElementById('movie_player') || document.querySelector('.html5-video-player'));
    var v = (p && p.querySelector('video')) || document.querySelector('video');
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
  function scheduleTick(){
    if (pending) return; pending = true;
    requestAnimationFrame(function(){ pending = false; tick(); });
  }
  function wantsPlayer(){
    var p = location.pathname;
    return p.indexOf('/watch') === 0 || p.indexOf('/shorts') === 0 || p.indexOf('/live') === 0 || p.indexOf('/embed') === 0;
  }
  function watchForPlayer(){
    if (!wantsPlayer()) { if (findObs) { findObs.disconnect(); findObs = null; } return; }
    if (findObs || (watchedPlayer && document.contains(watchedPlayer))) return;
    var root = document.body || document.documentElement;
    if (!root) return;
    findObs = new MutationObserver(function(){ scheduleAttach(); });
    findObs.observe(root, { childList: true, subtree: true });
  }
  function attachPlayer(){
    attachTimer = 0;
    var p = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
    if (p && p === watchedPlayer && document.contains(p)) {
      if (findObs) { findObs.disconnect(); findObs = null; }
      return;
    }
    if (playerObs) { playerObs.disconnect(); playerObs = null; }
    watchedPlayer = p;
    if (p) {
      if (findObs) { findObs.disconnect(); findObs = null; }
      playerObs = new MutationObserver(scheduleTick);
      playerObs.observe(p, { attributes: true, attributeFilter: ['class'] });
      scheduleTick();
    } else {
      watchForPlayer();
    }
  }
  function scheduleAttach(){
    if (attachTimer) return;
    attachTimer = setTimeout(attachPlayer, 500);
  }
  function start(){
    addStyle();
    attachPlayer();
    document.addEventListener('yt-navigate-finish', scheduleAttach);
    document.addEventListener('yt-page-data-updated', scheduleAttach);
    document.addEventListener('state-navigateend', scheduleAttach);
    document.addEventListener('loadstart', function(e){
      if (e.target && e.target.tagName === 'VIDEO') { attachPlayer(); scheduleTick(); }
    }, true);
    document.addEventListener('play', function(e){
      if (e.target && e.target.tagName === 'VIDEO') { attachPlayer(); scheduleTick(); }
    }, true);
    tick();
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
})();
""".trimIndent()
}
