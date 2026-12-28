package net.wzmn.wrappli.shell

import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.WeakHashMap

/**
 * TikTok, Facebook, Reddit and Instagram made lighter and without their ads and app nags.
 * The lighter parts always run on those sites; ad hiding only with "Block ads" ([ads]).
 *
 * - TikTok: the "open the app" and log-in walls that stop the feed after a few videos are
 *   removed and scrolling is given back.
 * - Facebook: sponsored and suggested posts hidden; videos and Reels kept as they are.
 * - Reddit: promoted posts and "use the app" banners and walls hidden.
 * - Instagram (as Instagram Lite): sponsored and suggested posts, the Reels tab and app banners
 *   hidden; videos play only when tapped.
 */
object SiteTweaks {
    private val scripts = WeakHashMap<WebView, MutableList<ScriptHandler>>()

    /** The app's "Site tweaks" setting. */
    var enabled = true

    fun install(w: WebView, ads: Boolean) {
        scripts.remove(w)?.forEach { it.remove() }
        if (!enabled) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val list = mutableListOf<ScriptHandler>()
        fun add(origins: Set<String>, body: String) {
            runCatching { list += WebViewCompat.addDocumentStartJavaScript(w, COMMON.replace("__ADS__", ads.toString()) + body + "\n})();", origins) }
        }
        add(setOf("https://tiktok.com", "https://*.tiktok.com"), TIKTOK)
        add(setOf("https://facebook.com", "https://*.facebook.com"), FACEBOOK)
        add(setOf("https://reddit.com", "https://*.reddit.com"), REDDIT)
        add(setOf("https://instagram.com", "https://*.instagram.com"), INSTAGRAM)
        runCatching { list += WebViewCompat.addDocumentStartJavaScript(w, RESUME, setOf("*")) }
        scripts[w] = list
    }

    /** Shared helpers; each site's part follows, and the whole is closed after it. */
    private const val COMMON = """
(function(){
  if (window.top !== window || window.__wrappliTweaks) return; window.__wrappliTweaks = true;
  var ADS = __ADS__;
  function css(t){ var s = document.createElement('style'); s.textContent = t; (document.head || document.documentElement).appendChild(s); }
  function onReady(f){ if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', f); else f(); }
  // One observer for all. Work in batches: at most four times a second, also while a feed keeps changing;
  // only what must be there before a video starts (soon) goes one frame after the change.
  var slow = [], quick = [], slowSet = false, quickSet = false, observed = false;
  function run(l){ l.forEach(function(f){ try { f(); } catch(e){} }); }
  function watch(f, soon){
    (soon ? quick : slow).push(f);
    onReady(function(){
      if (!observed) {
        observed = true;
        new MutationObserver(function(){
          if (quick.length && !quickSet) { quickSet = true; requestAnimationFrame(function(){ quickSet = false; run(quick); }); }
          if (slow.length && !slowSet) { slowSet = true; setTimeout(function(){ slowSet = false; run(slow); }, 250); }
        }).observe(document.body || document.documentElement, { childList: true, subtree: true });
      }
      f();
    });
  }
  function unlockScroll(){
    [document.documentElement, document.body].forEach(function(e){
      if (!e) return; e.style.setProperty('overflow', 'auto', 'important'); e.style.removeProperty('position');
    });
  }
  // Videos start only after a tap, and load nothing before it.
  var touched = 0;
  ['touchstart','pointerdown','keydown','click'].forEach(function(t){ addEventListener(t, function(){ touched = Date.now(); }, true); });
  function noAutoplay(){
    document.addEventListener('play', function(e){
      var v = e.target; if (!(v instanceof HTMLMediaElement)) return;
      if (Date.now() - touched > 1500 && !v.__wrappliOk) { v.pause(); } else v.__wrappliOk = true;
    }, true);
    watch(function(){ document.querySelectorAll('video:not([data-wr])').forEach(function(v){ v.setAttribute('data-wr',''); v.preload = 'none'; v.autoplay = false; }); }, true);
  }
  // A post whose label says it is an ad, in the languages most used here.
  var SPONSOR = /^(Sponsored|Bersponsor|Disponsori|Patrocinado|Sponsorisé|Gesponsert|Реклама|Sponsorlu|Promoted|Iklan)$/i;
  function hidePosts(sel, extra){
    document.querySelectorAll(sel).forEach(function(p){
      if (p.__wrChecked) return;
      var spans = p.querySelectorAll('span, a, div[aria-label]');
      for (var i = 0; i < spans.length && i < 80; i++) {
        var t = (spans[i].textContent || spans[i].getAttribute('aria-label') || '').trim();
        if (SPONSOR.test(t) || (extra && extra.test(t))) { p.style.setProperty('display', 'none', 'important'); break; }
      }
      p.__wrChecked = true;
    });
  }
"""

    /**
     * Videos longer than two minutes go on where they were left, on this site, kept in the page's
     * own storage (not for live streams; not in the last ten seconds).
     */
    private val RESUME = """
(function(){
  if (window.__wrappliResume) return; window.__wrappliResume = true;
  function key(v){
    var u = location.href.replace(/([?&])(t|start|time_continue)=[^&#]*/g, '${'$'}1').replace(/#.*${'$'}/, '');
    return 'wrappli-pos:' + u + '|' + Math.round(v.duration);
  }
  function ok(v){ return isFinite(v.duration) && v.duration > 120; }
  document.addEventListener('loadedmetadata', function(e){
    var v = e.target; if (!(v instanceof HTMLVideoElement) || !ok(v)) return;
    if (/[?&](t|start)=/.test(location.search)) return;
    try { var t = +localStorage.getItem(key(v)); if (t > 10 && t < v.duration - 10) v.currentTime = t; } catch(x){}
  }, true);
  var last = 0, active = null;
  function save(v){
    if (!v || !ok(v)) return;
    try { if (v.currentTime > v.duration - 10) localStorage.removeItem(key(v)); else localStorage.setItem(key(v), String(Math.floor(v.currentTime))); } catch(x){}
  }
  document.addEventListener('timeupdate', function(e){
    var v = e.target; if (!(v instanceof HTMLVideoElement) || !ok(v)) return;
    active = v;
    if (document.hidden) return;
    var now = Date.now(); if (now - last < 5000) return; last = now;
    save(v);
  }, true);
  document.addEventListener('pause', function(e){
    var v = e.target; if (v instanceof HTMLVideoElement && ok(v)) { active = v; save(v); }
  }, true);
  document.addEventListener('visibilitychange', function(){
    if (document.hidden && active) save(active);
  });
})();
"""

    private const val TIKTOK = """
  css('[class*="DivModalContainer"],[class*="ModalMask"],[id*="login-modal"],[class*="LoginModal"],[class*="DivLoginContainer"],' +
      '[class*="AppDownload"],[class*="DivBottomBanner"],[class*="OpenAppButton"],[class*="DivGuideContainer"],[class*="DownloadBanner"],' +
      '[data-e2e="launch-popup"],[data-e2e="bottom-login"],tiktok-cookie-banner{display:none!important}' +
      'html,body{overflow:auto!important}' +
      (ADS ? '[class*="DivAdBanner"],[data-e2e*="ad-"],div[class*="Sponsored"]{display:none!important}' : ''));
  // The counts TikTok keeps to decide when to stop the feed.
  try { Object.keys(localStorage).forEach(function(k){ if (/guest|login|swipe|watch_count|popup|teaser/i.test(k)) localStorage.removeItem(k); }); } catch(e){}
  try { Object.keys(sessionStorage).forEach(function(k){ if (/guest|login|swipe|watch_count|popup|teaser/i.test(k)) sessionStorage.removeItem(k); }); } catch(e){}
  watch(function(){
    var close = document.querySelector('[data-e2e="modal-close-inner-button"],[data-e2e="modal-close-button"]'); if (close) close.click();
    unlockScroll();
    document.querySelectorAll('[class*="DivVideoContainer"], [class*="DivItemContainer"]').forEach(function(e){ e.style.removeProperty('pointer-events'); });
  });
"""

    private const val FACEBOOK = """
  // Videos and Reels stay as they are; only app banners go, and animations.
  css('[data-sigil="m-open-app-banner"],#header-notices,[data-testid="msite-open-app-banner"]{display:none!important}' +
      '*{animation:none!important;transition:none!important}');
  if (ADS) watch(function(){ hidePosts('article, div[data-tracking-duration-id], div[data-focusable="true"][role="article"]', /^(Suggested for you|Disarankan untuk Anda|Saran untuk Anda)$/i); });
"""

    private const val REDDIT = """
  css('shreddit-ad-post,shreddit-comments-page-ad,[data-promoted="true"],.promotedlink,.promoted,ad-slot,faceplate-tracker[noun="ad"],' +
      'xpromo-nsfw-blocking-container,xpromo-app-selector,shreddit-async-loader[bundlename="app_selector"],[bundlename*="xpromo"],' +
      'shreddit-experience-tree,#xpromo-bottom-sheet,.XPromoPopup,.XPromoBottomBar{display:none!important}' +
      'html,body{overflow:auto!important}');
  watch(function(){
    unlockScroll();
    document.querySelectorAll('[blurred],shreddit-blurred-container').forEach(function(e){ e.removeAttribute('blurred'); });
    if (ADS) document.querySelectorAll('shreddit-post[promoted],article:has(shreddit-ad-post)').forEach(function(e){ e.style.setProperty('display','none','important'); });
  });
"""

    private const val INSTAGRAM = """
  css('a[href="/reels/"],a[href^="/reels"],[role="dialog"]:has(a[href*="apps.apple.com"]),[role="dialog"]:has(a[href*="play.google.com"]),' +
      'a[href*="play.google.com"]{display:none!important}' +
      '*{animation:none!important;transition:none!important}');
  noAutoplay();
  watch(function(){
    unlockScroll();
    if (ADS) hidePosts('article', /^(Suggested for you|Disarankan untuk Anda|Suggested posts|Postingan yang disarankan)$/i);
  });
"""
}
