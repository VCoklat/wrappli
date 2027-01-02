package net.wzmn.wrappli.shell

import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.WeakHashMap
import net.wzmn.wrappli.webmanifest.AdFilters
import net.wzmn.wrappli.webmanifest.AdRules
import org.json.JSONArray
import org.json.JSONObject

/**
 * Hides ad boxes on a page (part of [AdBlocker]). The lists have some forty thousand names for ad boxes; put into every
 * page, as a style sheet, they took a slow phone a fifth of a second for each page. So the page tells the names it has
 * (classes, ids, the beginnings of link addresses, titles and picture descriptions), each once, and gets only the rules
 * that hang on them, from the app's mapped rules file ([AdRules.Site]).
 */
internal object AdHider {
    private const val BRIDGE = "wrappliAds"
    private val installed = WeakHashMap<WebView, Boolean>()

    /**
     * Sites whose parts have made-up names of their own: the lists' common names never fit there, so only the rules
     * written for the site are put into its pages, and nothing watches them.
     */
    private val OWN_NAMES = setOf(
        "youtube.com", "facebook.com", "instagram.com", "threads.net", "threads.com", "tiktok.com", "x.com", "twitter.com",
        "whatsapp.com", "telegram.org", "netflix.com", "spotify.com",
    )

    private var lastHost: String? = null
    private var lastRules: AdRules? = null
    private var lastSite: AdRules.Site? = null

    /** Puts the script into every page of [w] from now on; [ask] gets each page's host, what it tells, and the way back. */
    fun install(w: WebView, ask: (String?, String, JavaScriptReplyProxy) -> Unit) {
        if (w in installed || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        installed[w] = true
        runCatching {
            WebViewCompat.addWebMessageListener(w, BRIDGE, setOf("*")) { _, message, origin, _, reply -> ask(origin.host, message.data ?: "", reply) }
            WebViewCompat.addDocumentStartJavaScript(w, SCRIPT, setOf("*"))
        }
    }

    /** What to answer to [told] by a page on [host]; null: nothing. */
    fun answer(rules: AdRules, host: String, told: String): String? {
        val site = lastSite?.takeIf { lastHost == host && lastRules === rules } ?: rules.site(host).also { lastSite = it; lastHost = host; lastRules = rules }
        // The first word of a page has no names yet.
        if (told.isNotEmpty()) return site.named(told.split(AdRules.SEPARATOR)).takeUnless { it.isEmpty }?.let { json(it, false) }
        val own = AdFilters.registrable(host) in OWN_NAMES
        return json(site.begin(own), site.common && !own)
    }

    /** All at once, from the lists' text. */
    fun answer(filters: AdFilters, host: String, told: String): String? =
        if (told.isNotEmpty()) null else json(AdRules.Hiding.of(filters.hiding(host)), false)

    private fun json(hide: AdRules.Hiding, more: Boolean) =
        JSONObject().put("groups", JSONArray(hide.groups)).put("rules", JSONArray(hide.rules)).put("more", more).toString()

    private val SCRIPT = """
(function(){
  var app = window.$BRIDGE;
  try { delete window.$BRIDGE; } catch (e) {}
  if (!app || window.top !== window || !/^https?:$/.test(location.protocol)) return;
  var NONE = '{display:none!important}', PARTS = '[class],[id],[title],[href],[alt]';
  var sheet = new CSSStyleSheet(), names = new Set(), classes = new Set(), fresh = [], vain = 0, quiet = 0, timer = 0, watcher = null;
  function put(rule){ sheet.insertRule(rule, sheet.cssRules.length); }
  // One bad selector spoils its whole group: one by one then.
  function hide(group){
    try { put(group.replace(/\u0001/g, ',') + NONE); }
    catch (e) { group.split('\u0001').forEach(function(s){ try { put(s + NONE); } catch (x) {} }); }
  }
  function name(n){ if (!names.has(n)) { names.add(n); fresh.push(n); } }
  function look(e){
    var v = e.getAttribute('class');
    if (v && !classes.has(v)) { classes.add(v); v.split(/\s+/).forEach(function(c){ if (c) name('.' + c); }); }
    if ((v = e.getAttribute('id'))) name('#' + v);
    if ((v = e.getAttribute('title'))) name('^t' + v.slice(0, 4).toLowerCase());
    if ((v = e.getAttribute('alt'))) name('^a' + v.slice(0, 4).toLowerCase());
    if ((v = e.getAttribute('href')) && (v = /^https?:\/\/(.{4})/.exec(v))) name('^h' + v[1].toLowerCase());
  }
  function ask(){
    timer = 0;
    app.postMessage(fresh.join('\u0001'));
    fresh = [];
    // So many new names and nothing among them: the page is left in peace.
    if (++vain > 60 && watcher) { watcher.disconnect(); names = classes = null; }
  }
  function tell(){ if (fresh.length && !timer) timer = setTimeout(ask, document.readyState === 'loading' ? 0 : 50); }
  var SKIP = {SCRIPT:1, STYLE:1, LINK:1, META:1, BR:1, path:1, use:1, g:1, OPTION:1, SOURCE:1}, waiting = [];
  // While a page is read at once, so no ad shows first; later in a moment when nothing is drawn or scrolled.
  // A feed that only brings more of the same is looked at every two seconds, all at once, until something new comes.
  function changed(records){
    if (document.readyState === 'loading' || !window.requestIdleCallback) return seen(records);
    var had = waiting.length;
    records.forEach(function(r){ if (r.addedNodes.length) waiting.push(r); });
    if (had || !waiting.length) return;
    var go = function(){ var w = waiting; waiting = []; if (names) seen(w); };
    if (quiet > 40) setTimeout(function(){ requestIdleCallback(go, {timeout: 150}); }, 2000); else requestIdleCallback(go, {timeout: 150});
  }
  function seen(records){
    var done = new Set(), loaded = document.readyState !== 'loading', had = fresh.length;
    records.forEach(function(r){ r.addedNodes.forEach(function(n){
      if (n.nodeType !== 1 || SKIP[n.nodeName] || (loaded && !n.isConnected)) return;
      // Its parent came too, and was looked through with all in it.
      if (!done.has(n.parentNode)) { look(n); n.querySelectorAll(PARTS).forEach(look); }
      done.add(n);
    }); });
    quiet = fresh.length > had ? 0 : quiet + 1;
    tell();
  }
  app.onmessage = function(e){
    var o = JSON.parse(e.data);
    o.groups.forEach(hide);
    o.rules.forEach(function(r){ try { put(r); } catch (x) {} });
    vain = 0;
    if (sheet.cssRules.length && Array.prototype.indexOf.call(document.adoptedStyleSheets, sheet) < 0) document.adoptedStyleSheets = [...document.adoptedStyleSheets, sheet];
    if (!o.more) return;
    document.querySelectorAll(PARTS).forEach(look);
    watcher = new MutationObserver(changed);
    watcher.observe(document, {childList: true, subtree: true});
    tell();
  };
  app.postMessage('');
})();
""".trimIndent()
}
