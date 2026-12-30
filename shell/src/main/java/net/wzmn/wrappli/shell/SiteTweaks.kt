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
        add(setOf("https://mangaread.org", "https://*.mangaread.org"), MANGA)
        add(CALM, CALMER)
        runCatching { list += WebViewCompat.addDocumentStartJavaScript(w, RESUME, setOf("*")) }
        scripts[w] = list
    }

    /** Shared helpers; each site's part follows, and the whole is closed after it. */
    private const val COMMON = """
(function(){
  if (window.top !== window || window.__wrappliTweaks) return; window.__wrappliTweaks = true;
  var ADS = __ADS__;
  function css(t){ var s = document.createElement('style'); s.textContent = t; (document.head || document.documentElement).appendChild(s); }
  // Slides, fades and blur cost a slow phone the most. Very short, not none: what waits for their end still hears of it.
  var QUIET = '*,*::before,*::after{transition-duration:.01ms!important;transition-delay:0s!important;scroll-behavior:auto!important;-webkit-backdrop-filter:none!important;backdrop-filter:none!important}';
  function onReady(f){ if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', f); else f(); }
  // One observer for all. Work in batches: only newly added containers go to slow/quick callbacks,
  // avoiding full-document scans and forced reflows during SPA page transitions (e.g. Instagram).
  var SKIP = { SVG:1, PATH:1, G:1, CIRCLE:1, RECT:1, LINE:1, SCRIPT:1, STYLE:1, LINK:1, META:1, BR:1, HR:1 };
  var slow = [], quick = [], slowNodes = [], quickNodes = [], slowSet = false, quickSet = false, observed = false;
  var hasSet = typeof Set === 'function', slowSeen = hasSet ? new Set() : null, quickSeen = hasSet ? new Set() : null;
  function run(l, nodes){ l.forEach(function(f){ try { f(nodes); } catch(e){} }); }
  function watch(f, soon){
    (soon ? quick : slow).push(f);
    onReady(function(){
      if (!observed) {
        observed = true;
        new MutationObserver(function(ms){
          var qHit = false, sHit = false;
          for (var i = 0; i < ms.length; i++) {
            var added = ms[i].addedNodes;
            for (var j = 0; j < added.length; j++) {
              var n = added[j];
              if (!n || n.nodeType !== 1 || SKIP[n.tagName]) continue;
              if (quick.length && (n.tagName === 'VIDEO' || n.childElementCount > 0)) {
                if (!quickSeen || !quickSeen.has(n)) { if (quickSeen) quickSeen.add(n); quickNodes.push(n); qHit = true; }
              }
              if (slow.length && n.childElementCount > 0) {
                if (!slowSeen || !slowSeen.has(n)) { if (slowSeen) slowSeen.add(n); slowNodes.push(n); sHit = true; }
              }
            }
          }
          if (qHit && !quickSet) {
            quickSet = true;
            requestAnimationFrame(function(){
              quickSet = false;
              var batch = quickNodes; quickNodes = []; if (quickSeen) quickSeen.clear();
              run(quick, batch);
            });
          }
          if (sHit && !slowSet) {
            slowSet = true;
            setTimeout(function(){
              slowSet = false;
              var batch = slowNodes; slowNodes = []; if (slowSeen) slowSeen.clear();
              run(slow, batch);
            }, 250);
          }
        }).observe(document.body || document.documentElement, { childList: true, subtree: true });
      }
      f(null);
    });
  }
  function unlockScroll(){
    [document.documentElement, document.body].forEach(function(e){
      if (!e) return;
      var st = getComputedStyle(e);
      if (st.overflow === 'hidden' || st.overflowY === 'hidden') e.style.setProperty('overflow', 'auto', 'important');
      if (e.style.position === 'fixed' || st.position === 'fixed') e.style.removeProperty('position');
    });
  }
  // Videos start only after a tap, and load nothing before it.
  var touched = 0;
  ['touchstart','pointerdown','keydown','click'].forEach(function(t){ addEventListener(t, function(){ touched = Date.now(); }, true); });
  function markVideo(v){
    if (v.hasAttribute('data-wr')) return;
    v.setAttribute('data-wr', ''); v.preload = 'none'; v.autoplay = false;
  }
  function noAutoplay(){
    document.addEventListener('play', function(e){
      var v = e.target; if (!(v instanceof HTMLMediaElement)) return;
      if (Date.now() - touched > 1500 && !v.__wrappliOk) { v.pause(); } else v.__wrappliOk = true;
    }, true);
    watch(function(nodes){
      if (!nodes) { document.querySelectorAll('video:not([data-wr])').forEach(markVideo); return; }
      for (var i = 0; i < nodes.length; i++) {
        var n = nodes[i];
        if (!n.isConnected) continue;
        if (n.tagName === 'VIDEO') { markVideo(n); continue; }
        if (n.querySelectorAll) n.querySelectorAll('video:not([data-wr])').forEach(markVideo);
      }
    }, true);
  }
  // Pause/stop preloading videos far off screen (e.g. Facebook Reels next/previous cards).
  function trimOffscreenVideos(){
    if (!window.IntersectionObserver) return;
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
      if (!nodes) { document.querySelectorAll('video').forEach(track); return; }
      for (var i = 0; i < nodes.length; i++) {
        var n = nodes[i];
        if (!n.isConnected) continue;
        if (n.tagName === 'VIDEO') { track(n); continue; }
        if (n.querySelectorAll) n.querySelectorAll('video').forEach(track);
      }
    }, true);
  }
  // A post whose label says it is an ad, in the languages most used here.
  var SPONSOR = /^(Sponsored|Bersponsor|Disponsori|Patrocinado|Sponsorisé|Gesponsert|Реклама|Sponsorlu|Promoted|Iklan)$/i;
  function checkPost(p, extra){
    if (!p || p.__wrChecked || !p.isConnected) return;
    var spans = p.querySelectorAll('span, a, div[aria-label]');
    for (var i = 0; i < spans.length && i < 60; i++) {
      var el = spans[i];
      var t = el.getAttribute('aria-label');
      if (!t && el.childElementCount === 0 && el.firstChild && el.firstChild.nodeType === 3) t = el.firstChild.nodeValue;
      if (!t) continue;
      t = t.trim();
      if (t.length > 0 && t.length <= 40 && (SPONSOR.test(t) || (extra && extra.test(t)))) { p.style.setProperty('display', 'none', 'important'); break; }
    }
    p.__wrChecked = true;
  }
  function hidePosts(sel, extra, nodes){
    if (!nodes) { document.querySelectorAll(sel).forEach(function(p){ checkPost(p, extra); }); return; }
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (!n.isConnected) continue;
      if (n.matches && n.matches(sel)) checkPost(n, extra);
      if (n.querySelectorAll) n.querySelectorAll(sel).forEach(function(p){ checkPost(p, extra); });
    }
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
  // Active Reels stay as they are; offscreen videos stop preloading, app banners and animations go.
  css('[data-sigil="m-open-app-banner"],#header-notices,[data-testid="msite-open-app-banner"]{display:none!important}' +
      '*{animation:none!important}' + QUIET);
  trimOffscreenVideos();
  if (ADS) watch(function(nodes){ hidePosts('article, div[data-tracking-duration-id], div[data-focusable="true"][role="article"]', /^(Suggested for you|Disarankan untuk Anda|Saran untuk Anda)$/i, nodes); });
"""

    /** Sites of every day whose own parts are left as they are: only without slides and blur. */
    private val CALM = listOf("mail.yahoo.com", "shopee.co.id", "weebcentral.com", "claude.ai").flatMap { listOf("https://$it", "https://*.$it") }.toSet()
    private const val CALMER = "\n  css(QUIET);\n"

    /** What is not on the screen is not drawn: the start page has a hundred covers. */
    private const val MANGA = """
  css('.page-item-detail,.wp-manga-chapter{content-visibility:auto;contain-intrinsic-size:auto 150px}.wp-manga-chapter{contain-intrinsic-size:auto 40px}' + QUIET);
"""

    private const val REDDIT = """
  css('shreddit-ad-post,shreddit-comments-page-ad,[data-promoted="true"],.promotedlink,.promoted,ad-slot,faceplate-tracker[noun="ad"],' +
      'xpromo-nsfw-blocking-container,xpromo-app-selector,shreddit-async-loader[bundlename="app_selector"],[bundlename*="xpromo"],' +
      'shreddit-experience-tree,#xpromo-bottom-sheet,.XPromoPopup,.XPromoBottomBar{display:none!important}' +
      'html,body{overflow:auto!important}' + QUIET);
  watch(function(){
    unlockScroll();
    document.querySelectorAll('[blurred],shreddit-blurred-container').forEach(function(e){ e.removeAttribute('blurred'); });
    if (ADS) document.querySelectorAll('shreddit-post[promoted],article:has(shreddit-ad-post)').forEach(function(e){ e.style.setProperty('display','none','important'); });
  });
"""

    private const val INSTAGRAM = """
  css('a[href="/reels/"],a[href^="/reels"],a[href*="play.google.com"]{display:none!important}' +
      '*{animation:none!important}' + QUIET);
  var APP_LINK = 'a[href*="apps.apple.com"],a[href*="play.google.com"]';
  function checkAppDialog(d){
    if (!d || d.__wrDlg || !d.isConnected) return;
    if (d.querySelector && d.querySelector(APP_LINK)) {
      d.style.setProperty('display', 'none', 'important');
      d.__wrDlg = true;
    }
  }
  function hideAppDialogs(nodes){
    if (!nodes) { document.querySelectorAll('[role="dialog"]').forEach(checkAppDialog); return; }
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (!n.isConnected) continue;
      if (n.matches && n.matches('[role="dialog"]')) { checkAppDialog(n); continue; }
      if (n.closest) {
        var parentDlg = n.closest('[role="dialog"]');
        if (parentDlg && !parentDlg.__wrDlg && ((n.matches && n.matches(APP_LINK)) || (n.querySelector && n.querySelector(APP_LINK)))) {
          parentDlg.style.setProperty('display', 'none', 'important');
          parentDlg.__wrDlg = true;
          continue;
        }
      }
      if (n.querySelectorAll) {
        var ds = n.querySelectorAll('[role="dialog"]');
        for (var j = 0; j < ds.length; j++) checkAppDialog(ds[j]);
      }
    }
  }
  noAutoplay();
  watch(function(nodes){
    unlockScroll();
    hideAppDialogs(nodes);
    if (ADS) hidePosts('article', /^(Suggested for you|Disarankan untuk Anda|Suggested posts|Postingan yang disarankan)$/i, nodes);
  });
"""
}
