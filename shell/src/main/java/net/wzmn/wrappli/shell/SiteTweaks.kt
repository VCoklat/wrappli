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
 * - Instagram (as Instagram Lite): sponsored and suggested posts and app banners
 *   hidden; videos play only when tapped.
 */
object SiteTweaks {
    private val scripts = WeakHashMap<WebView, MutableList<ScriptHandler>>()

    /** The app's "Site tweaks" setting. */
    var enabled = true

    /** The app's "Videos play when tapped". */
    var tapVideos = false

    fun install(w: WebView, ads: Boolean) {
        scripts.remove(w)?.forEach { it.remove() }
        if (!enabled && !tapVideos) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val list = mutableListOf<ScriptHandler>()
        scripts[w] = list
        if (tapVideos) runCatching { list += WebViewCompat.addDocumentStartJavaScript(w, TAP, setOf("*")) }
        if (!enabled) return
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
  // A page that is held in place for a question keeps its place in "top": let go without that, it began again at the top.
  function letGo(e, st){
    var d = document.querySelectorAll('[role="dialog"]');
    for (var i = 0; i < d.length; i++) if (d[i].offsetHeight > 0) return;
    var y = -parseInt(e.style.top || st.top || '0', 10);
    e.style.removeProperty('position');
    if (y > 0) { e.style.removeProperty('top'); window.scrollTo(0, y); }
  }
  function unlockScroll(){
    [document.documentElement, document.body].forEach(function(e){
      if (!e) return;
      var st = getComputedStyle(e);
      if (st.overflow === 'hidden' || st.overflowY === 'hidden') e.style.setProperty('overflow', 'auto', 'important');
      if (e.style.position === 'fixed' || st.position === 'fixed') letGo(e, st);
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
  var SPONSOR = /^(Sponsored|Bersponsor|Disponsori|Patrocinado|Sponsorisé|Gesponsert|Реклама|Sponsorlu|Promoted|Iklan|Ad|Ads|Anuncio|Anúncio|Publicité|Anzeige|Konten bersponsor|Paid partnership ad)$/i;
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
    if (!p || p.__wrChecked || !p.isConnected) return;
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
    if (!nodes) { document.querySelectorAll(sel).forEach(function(p){ checkPost(p, extra); }); return; }
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (!n.isConnected) continue;
      if (n.matches && n.matches(sel)) checkPost(n, extra);
      else if (n.closest) { var in_ = n.closest(sel); if (in_) checkPost(in_, extra); }
      if (n.querySelectorAll) n.querySelectorAll(sel).forEach(function(p){ checkPost(p, extra); });
    }
  }
"""

    /**
     * What a site plays by itself without sound when it is scrolled into sight (Android's own rule only holds what has sound)
     * waits for a tap. A swipe is no tap. Once started it may go on, also after it ran out of data or the site paused it.
     */
    private const val TAP = """
(function(){
  if (window.__wrappliTap) return; window.__wrappliTap = true;
  var at = -1e9, may = new WeakSet(), play = HTMLMediaElement.prototype.play;
  function tapped(){ return performance.now() - at < 1500; }
  addEventListener('click', function(e){ if (e.isTrusted) at = performance.now(); }, true);
  addEventListener('keydown', function(e){ if (e.isTrusted && (e.key === ' ' || e.key === 'Enter')) at = performance.now(); }, true);
  function ok(v){ if (tapped()) may.add(v); return may.has(v) || !(v.muted || v.volume === 0); }
  HTMLMediaElement.prototype.play = function(){
    if (ok(this)) return play.apply(this, arguments);
    this.autoplay = false;
    return Promise.reject(new DOMException('play() needs a tap', 'NotAllowedError'));
  };
  // (the "autoplay" in the page itself, which calls nothing)
  document.addEventListener('play', function(e){ var v = e.target; if (v instanceof HTMLMediaElement && !ok(v)) { v.autoplay = false; v.pause(); } }, true);
})();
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

    private const val FACEBOOK = """
  // Active Reels stay as they are; offscreen videos stop preloading, app banners and animations go.
  css('[data-sigil="m-open-app-banner"],#header-notices,[data-testid="msite-open-app-banner"]{display:none!important}' +
      '*,*::before,*::after{animation-duration:.01ms!important;animation-delay:0s!important;animation-iteration-count:1!important}' + QUIET);
  trimOffscreenVideos();
  if (ADS) watch(function(nodes){ hidePosts('article, div[data-tracking-duration-id], div[data-focusable="true"][role="article"]', /^(Suggested for you|Disarankan untuk Anda|Saran untuk Anda)$/i, nodes); });
"""

    /** Sites of every day whose own parts are left as they are: only without slides and blur. */
    private val CALM = listOf("mail.yahoo.com", "shopee.co.id", "weebcentral.com", "claude.ai").flatMap { listOf("https://$it", "https://*.$it") }.toSet()
    private const val CALMER = "\n  css(QUIET);\n"

    /** What is not on the screen is not drawn: the start page has a hundred covers. */
    private const val MANGA = """
  css('.page-item-detail,.wp-manga-chapter{content-visibility:auto;contain-intrinsic-size:auto 150px}.wp-manga-chapter{contain-intrinsic-size:auto 40px}' + QUIET);
  // The row at the top that turns by itself every few seconds: with a finger only.
  addEventListener('load', function(){ setTimeout(function(){ try { var j = window.jQuery; if (j && j.fn.slick) j('.slick-initialized').each(function(){ j(this).slick('slickPause'); this.slick.options.autoplay = false; }); } catch(e){} }, 1500); });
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
  // The feed thrown to its beginning in one go, on the same page and without a tap: back to where the person was.
  var wasY = 0, wasAt = '', tapped = 0, brought = 0;
  addEventListener('click', function(){ tapped = Date.now(); }, true);
  addEventListener('popstate', function(){ tapped = Date.now(); });
  addEventListener('scroll', function(){
    var y = window.pageYOffset;
    // (a page held still under a dialog stands at its top)
    if (!document.body || y < 5 && getComputedStyle(document.body).position === 'fixed') return;
    var now = Date.now(), h = window.innerHeight;
    if (y < 5 && wasY > h * 1.5 && wasAt === location.href && now - tapped > 1500 && now - brought > 2000 && document.documentElement.scrollHeight > wasY + h * 0.5) {
      brought = now; window.scrollTo(0, wasY); return;
    }
    wasY = y; wasAt = location.href;
  }, {passive: true});
  css('a[href*="play.google.com"]{display:none!important}' +
      '*,*::before,*::after{animation-duration:.01ms!important;animation-delay:0s!important;animation-iteration-count:1!important}' + QUIET);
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
    if (!d || d.__wrDlg || !d.isConnected) return;
    if (d.querySelector && d.querySelector(APP_LINK)) {
      d.style.setProperty('display', 'none', 'important');
      d.__wrDlg = true;
      leaveAppDialog(d);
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
          leaveAppDialog(parentDlg);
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
    clearPost(nodes);
    hideTopButton(nodes || [document.body || document.documentElement]);
    if (nodes) leaveAppSheet(nodes);
    lookAgain();
    if (ADS) hidePosts('article', /^(Suggested for you|Disarankan untuk Anda|Suggested posts|Postingan yang disarankan)$/i, nodes);
  });
"""
}
