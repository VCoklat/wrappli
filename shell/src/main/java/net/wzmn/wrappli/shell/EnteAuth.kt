package net.wzmn.wrappli.shell

import android.util.Log
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Ente Auth's web page (two-step codes) without a connection. The page itself comes from [OfflineStore]; what it asks its
 * server for, the codes and their key, is kept here as it came: encrypted with the user's own password, which the page
 * asks for and checks on the phone. It lies with the page's own sign-in and goes with it at sign-out.
 *
 * The answer also tells the server's time, by which the page corrects the phone's clock. Said again later that time is
 * wrong, and so would be every code: a kept answer is given back without it, and the phone's own clock counts.
 */
internal object EnteAuth {
    private val HOSTS = setOf("auth.ente.com", "auth.ente.io")

    fun isIt(host: String?) = host?.lowercase() in HOSTS

    /** Asked by the page itself, and kept by [SCRIPT]: a copy of the store would tell an old time. */
    fun isServer(host: String?) = host?.lowercase().let { it == "api.ente.com" || it == "api.ente.io" }

    fun install(w: WebView, config: ShellConfig) {
        if (!isIt(config.startUrl.host) || config.incognito || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val origins = HOSTS.map { "https://$it" }.toSet()
        SlowKey.install(w, origins)
        runCatching { WebViewCompat.addDocumentStartJavaScript(w, SCRIPT + KEY_SCRIPT, origins) }
            .onFailure { Log.w("Wrappli", "codes offline: $it") }
    }

    private const val SCRIPT = """
(function(){
  if (window.top !== window || window.__wrappliCodes || !window.fetch) return; window.__wrappliCodes = true;
  var was = window.fetch, KEY = 'wrappli.codes:', WAIT = 8000;
  function named(u, o){
    if ((o && o.method || (u && u.method) || 'GET').toUpperCase() !== 'GET') return null;
    try { u = new URL(typeof u === 'string' ? u : u.url || String(u), location.href); } catch (e) { return null; }
    return u.protocol === 'https:' && /^api\.ente\.(com|io)$/.test(u.hostname) && /^\/authenticator\/(key|entity\/diff)$/.test(u.pathname) ? u.pathname + u.search : null;
  }
  function kept(k){
    var t = null; try { t = localStorage.getItem(KEY + k); } catch (e) {}
    return t === null ? null : new Response(t, { status: 200, headers: { 'Content-Type': 'application/json' } });
  }
  function keep(k, t){
    try {
      var v = JSON.parse(t); delete v.timestamp;
      localStorage.setItem(KEY + k, JSON.stringify(v));
    } catch (e) {}
  }
  window.fetch = function(u, o){
    var k = named(u, o), self = this === undefined ? window : this, args = arguments;
    if (!k) return was.apply(self, args);
    if (navigator.onLine === false) { var now = kept(k); if (now) return Promise.resolve(now); }
    return new Promise(function(yes, no){
      var done = false;
      function end(f, x){ if (!done) { done = true; clearTimeout(late); f(x); } }
      // A network that is there and leads nowhere: not for longer than this, if there is a copy.
      var late = setTimeout(function(){ var c = kept(k); if (c) end(yes, c); }, WAIT);
      was.apply(self, args).then(function(r){
        if (r.ok) r.clone().text().then(function(t){ keep(k, t); }, function(){});
        // Signed out elsewhere (401) is for the page to know; a server that is down is not.
        end(yes, r.status >= 500 && kept(k) || r);
      }, function(e){ var c = kept(k); if (c) end(yes, c); else end(no, e); });
    });
  };
  // The page that asks for the password is only seen at the second start: fetched ahead, once for each version of the site.
  addEventListener('load', function(){ setTimeout(function(){
    var id = window.__NEXT_DATA__ && window.__NEXT_DATA__.buildId, mark = 'wrappli.pages';
    try { if (!id || navigator.onLine === false || localStorage.getItem(mark) === id) return; } catch (e) { return; }
    var files = {};
    Promise.all(['/', '/login', '/credentials', '/auth'].map(function(p){
      return was.call(window, p).then(function(r){ if (!r.ok) throw new Error(p); return r.text(); }).then(function(t){
        (t.match(/\/_next\/static\/[^"'\\ ]+/g) || []).forEach(function(f){ files[f] = 1; });
      });
    })).then(function(){
      return Promise.all(Object.keys(files).map(function(f){ return was.call(window, f).then(function(r){ if (!r.ok) throw new Error(f); return r.arrayBuffer(); }); }));
    }).then(function(){ localStorage.setItem(mark, id); }).catch(function(){});
  }, 4000); });
})();
"""

    /**
     * The page asks a worker of its own ("comlink") for the key. That is asked first, as always; where it fails, the app works
     * it out ([SlowKey]), and the page gets that as the worker's answer.
     */
    private const val KEY_SCRIPT = """
(function(){
  var app = window.${SlowKey.NAME};
  if (window.top !== window || !app || window.__wrappliKey) return; window.__wrappliKey = true;
  var waits = {}, n = 0, post = MessagePort.prototype.postMessage;
  app.onmessage = function(e){ var m = JSON.parse(e.data), f = waits[m.n]; delete waits[m.n]; if (f) f(m.key); };
  MessagePort.prototype.postMessage = function(d){
    var port = this, a = d && d.argumentList;
    if (!d || d.type !== 'APPLY' || !d.path || d.path[d.path.length - 1] !== 'deriveKey' || !a || a.length !== 4) return post.apply(port, arguments);
    var v = a.map(function(x){ return x && x.value; });
    if (typeof v[0] !== 'string' || typeof v[1] !== 'string' || typeof v[2] !== 'number' || typeof v[3] !== 'number') return post.apply(port, arguments);
    var id = 'wrappli-' + d.id, mine = {};
    for (var k in d) mine[k] = d[k];
    mine.id = id;
    function tell(x){ x.id = d.id; port.dispatchEvent(new MessageEvent('message', { data: x })); }
    port.addEventListener('message', function on(e){
      var r = e.data; if (!r || r.id !== id) return;
      port.removeEventListener('message', on); e.stopImmediatePropagation();
      var failed = r.type === 'HANDLER' && r.name === 'throw';
      if (!failed) return tell(r);
      var q = ++n;
      waits[q] = function(key){ tell(key ? { type: 'RAW', value: key } : r); };
      app.postMessage(JSON.stringify({ n: q, password: v[0], salt: v[1], passes: v[2], memory: v[3] }));
    });
    return post.call(port, mine);
  };
})();
"""
}
