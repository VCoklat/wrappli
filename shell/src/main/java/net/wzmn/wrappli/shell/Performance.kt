package net.wzmn.wrappli.shell

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.wzmn.wrappli.webmanifest.AdFilters
import net.wzmn.wrappli.webmanifest.HttpCopy
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The app's performance settings (in Wrappli: Media):
 * frame-rate limit and paused hidden frames (scripts), web fonts and heavy embeds refused
 * ([intercept]), offline mode ([OfflineStore]) and instant start ([InstantStart]).
 */
object Performance {
    var fps = 30
    var pauseFrames = true
    var blockFonts = false
    var blockHeavy = false

    private val scripts = WeakHashMap<WebView, MutableList<ScriptHandler>>()

    fun from(config: ShellConfig) {
        fps = config.fpsLimit; pauseFrames = config.pauseHiddenFrames
        blockFonts = config.blockFonts; blockHeavy = config.blockHeavyScripts
    }

    fun install(w: WebView) {
        scripts.remove(w)?.forEach { it.remove() }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val list = mutableListOf<ScriptHandler>()
        if (fps in 1..59) runCatching { list += WebViewCompat.addDocumentStartJavaScript(w, FPS.replace("__FPS__", fps.toString()), setOf("*")) }
        if (pauseFrames) runCatching { list += WebViewCompat.addDocumentStartJavaScript(w, FRAMES, setOf("*")) }
        scripts[w] = list
    }

    /** Embeds of other sites that weigh most: comments, chat, social buttons and feeds, share bars. */
    private val HEAVY = listOf(
        "disqus.com", "disquscdn.com", "platform.twitter.com", "syndication.twitter.com", "connect.facebook.net",
        "addthis.com", "addtoany.com", "sharethis.com", "platform.linkedin.com", "assets.pinterest.com", "cdn.embedly.com",
        "js.driftt.com", "drift.com", "js.hs-scripts.com", "js.hsforms.net", "js.usemessages.com", "widget.trustpilot.com",
        "embed.tawk.to", "static.zdassets.com", "widget.intercom.io", "client.crisp.chat", "cdn.livechatinc.com",
        "apis.google.com", "maps.googleapis.com", "maps.gstatic.com", "www.instagram.com/embed", "s.pinimg.com",
    )
    private val FONT_HOSTS = setOf("fonts.gstatic.com", "fonts.googleapis.com", "use.typekit.net", "p.typekit.net", "fonts.bunny.net", "use.fontawesome.com")
    private val FONT_EXT = Regex("\\.(woff2?|ttf|otf|eot)$", RegexOption.IGNORE_CASE)
    /** Icon fonts draw buttons; without them pages show empty boxes. */
    private val ICON_FONT = Regex("icon|awesome|material|symbol|glyph|fa-", RegexOption.IGNORE_CASE)

    fun intercept(
        request: WebResourceRequest,
        pageHost: String?,
        host: String? = request.url.host?.lowercase(),
        path: String = request.url.path.orEmpty(),
        urlString: (() -> String)? = null,
    ): WebResourceResponse? {
        // A slow line spends seconds on a font, and until then its text is not seen; FB/IG text fonts also fall back cleanly to system Roboto.
        val effFonts = blockFonts || (Efficiency.on && (SlowLine.slow || Efficiency.isDynamicSocial(pageHost)))
        if (request.isForMainFrame || (!effFonts && !blockHeavy)) return null
        val h = host ?: return null
        if (effFonts && (FONT_EXT.containsMatchIn(path) || (h in FONT_HOSTS && !path.contains("icon", true))) &&
            !ICON_FONT.containsMatchIn(urlString?.invoke() ?: request.url.toString())
        ) return empty()
        if (blockHeavy) {
            // The short list first: whose page it is only matters for a file that is on it.
            val hp = h + path
            if (HEAVY.any { entry -> if (entry.contains('/')) hp.startsWith(entry) else h == entry || h.endsWith(".$entry") } &&
                (pageHost == null || AdFilters.registrable(pageHost.lowercase()) != AdFilters.registrable(h))
            ) return empty()
        }
        return null
    }

    private fun empty() = WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /** Script animations at most __FPS__ frames a second (scrolling and video are drawn elsewhere). */
    private const val FPS = """
(function(){
  if (window.__wrappliFps) return; window.__wrappliFps = true;
  var raf = window.requestAnimationFrame && window.requestAnimationFrame.bind(window);
  var caf = window.cancelAnimationFrame && window.cancelAnimationFrame.bind(window);
  if (!raf) return;
  var interval = 1000 / __FPS__, last = 0, queue = [], next = 0, all = new Map(), waiting = false, timer = 0, rafId = 0;
  function cancelPending(){
    if (timer) { clearTimeout(timer); timer = 0; }
    if (rafId && caf) caf(rafId);
    rafId = 0;
    waiting = false;
  }
  function schedule(){
    if (document.hidden || waiting || !queue.length) return;
    waiting = true;
    // Straight to the timer: a frame asked for only to find that it is too early wakes the phone for nothing.
    // 8 ms early, else the frame aimed at is missed and the next one is late.
    var wait = last ? interval - (performance.now() - last) - 8 : 0;
    if (wait > 2) timer = setTimeout(onTimer, Math.floor(wait));
    else rafId = raf(run);
  }
  function onTimer(){
    timer = 0;
    if (document.hidden || !waiting) { waiting = false; return; }
    rafId = raf(run);
  }
  function run(t){
    rafId = 0;
    if (document.hidden || !waiting) { waiting = false; return; }
    var gap = t - last;
    if (gap < interval - 2) {
      timer = setTimeout(onTimer, Math.max(1, Math.floor(interval - gap - 8)));
      return;
    }
    last = t; waiting = false;
    var q = queue; queue = [];
    for (var i = 0; i < q.length; i++) {
      var e = q[i]; all.delete(e.id);
      if (e.off) continue;
      try { e.f(t); } catch (x) { setTimeout(function(){ throw x; }); }
    }
  }
  document.addEventListener('visibilitychange', function(){
    if (document.hidden) cancelPending();
    else schedule();
  });
  window.requestAnimationFrame = function(f){
    var e = { id: ++next, f: f, off: false }; all.set(e.id, e); queue.push(e);
    schedule();
    return e.id;
  };
  window.cancelAnimationFrame = function(id){ var e = all.get(id); if (e) { e.off = true; all.delete(id); } };
})();
"""

    /** Frames out of sight for a few seconds are emptied; back in sight, loaded again. */
    private const val FRAMES = """
(function(){
  if (window.top !== window || /^web\.whatsapp\.com$/.test(location.hostname) || window.__wrappliFrames || !window.IntersectionObserver) return; window.__wrappliFrames = true;
  var timers = new WeakMap();
  var io = new IntersectionObserver(function(es){
    es.forEach(function(e){
      var f = e.target;
      if (e.isIntersecting) {
        clearTimeout(timers.get(f));
        var s = f.getAttribute('data-wr-src'); if (s) { f.removeAttribute('data-wr-src'); f.src = s; }
      } else {
        timers.set(f, setTimeout(function(){
          if (document.fullscreenElement === f) return;
          var s = f.getAttribute('src'); if (!s || !/^https?:/.test(s)) return;
          f.setAttribute('data-wr-src', s); f.src = 'about:blank';
        }, 4000));
      }
    });
  }, { rootMargin: '300px' });
  var SKIP = { SVG:1, PATH:1, G:1, SCRIPT:1, STYLE:1, LINK:1, META:1, IMG:1, VIDEO:1, AUDIO:1, CANVAS:1, BR:1, HR:1, INPUT:1, BUTTON:1 };
  var observed = typeof WeakSet === 'function' ? new WeakSet() : null;
  function observeFrame(f){
    if (observed) { if (observed.has(f)) return; observed.add(f); }
    io.observe(f);
  }
  function watch(n){
    if (!n || n.nodeType !== 1 || !n.isConnected) return;
    if (n.tagName === 'IFRAME') { observeFrame(n); return; }
    if (n.childElementCount > 0 && n.querySelectorAll) {
      var list = n.querySelectorAll('iframe');
      for (var k = 0; k < list.length; k++) observeFrame(list[k]);
    }
  }
  var pending = [], seen = typeof Set === 'function' ? new Set() : null, flushTimer = 0;
  function flush(){
    flushTimer = 0;
    var batch = pending; pending = [];
    if (seen) seen.clear();
    for (var i = 0; i < batch.length; i++) watch(batch[i]);
  }
  var frames = document.getElementsByTagName('iframe');
  new MutationObserver(function(ms){
    if (!frames.length) return;
    for (var i = 0; i < ms.length; i++) {
      var added = ms[i].addedNodes;
      for (var j = 0; j < added.length; j++) {
        var n = added[j];
        if (!n || n.nodeType !== 1 || SKIP[n.tagName]) continue;
        if (n.tagName !== 'IFRAME' && n.childElementCount === 0) continue;
        if (seen) { if (seen.has(n)) continue; seen.add(n); }
        pending.push(n);
      }
    }
    if (pending.length && !flushTimer) flushTimer = setTimeout(flush, 150);
  }).observe(document.documentElement, { childList: true, subtree: true });
})();
"""
}

/**
 * Offline mode: every page and file the app loads is kept on the phone (not the browser cache,
 * which Android may empty); without a connection they come from there. Only GET requests;
 * sound and video streams (ranges) are left to the network.
 *
 * With a connection the kept copy saves data too, by the rules browsers follow ([HttpCopy]): a file the
 * site said is still good is not asked for at all, any other is asked for "only if it changed".
 */
object OfflineStore {
    var on = false
    /** The page is being loaded again at the user's word: its files are asked about, also those still good. */
    @Volatile var reloading = false
    private lateinit var dir: File
    /** Files up to 4 MB buffer in memory first so broken transfers fall back cleanly to any older copy. */
    private const val STREAM_THRESHOLD = 4 * 1024 * 1024
    /** With an older copy to fall back to: so much has to come first, as a sign that the site and the line work. */
    private const val BEGUN = 32 * 1024
    /** Single-file cap (no per-app total cap so large offline apps like Office work completely). */
    private const val MAX_FILE = 256L * 1024 * 1024
    /** Together at most so much; past it, what was not opened for the longest time goes first ... */
    private const val MAX_TOTAL = 600L * 1024 * 1024
    /** ... but nothing of the last week: an app that is itself larger (an office) stays whole. */
    private const val KEEP_MS = 7 * 24 * 60 * 60 * 1000L
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    /** Keep at least 200 MB free on the device before writing new copies. */
    private const val MIN_FREE_BYTES = 200L * 1024 * 1024
    private const val MAX_CACHE_ENTRIES = 1024
    private val PACKS = Regex("\\.(m?js|css|json|svg|wasm)$", RegexOption.IGNORE_CASE)
    private val CHARSET = Regex("charset=([^;]+)", RegexOption.IGNORE_CASE)
    private const val HEX = "0123456789abcdef"

    /** A buffer read back without being copied. */
    private class Buffer : ByteArrayOutputStream(16 * 1024) {
        val bytes: ByteArray get() = buf
        fun stream() = ByteArrayInputStream(buf, 0, count)
    }

    private sealed class CacheEntry {
        class Hit(val copy: Copy) : CacheEntry()
        object Miss : CacheEntry()
    }

    private val cache = LruCache<String, CacheEntry>(MAX_CACHE_ENTRIES)
    private val revalidating = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val bgExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "wrappli-offline").apply { isDaemon = true }
    }

    private fun storeDir(ctx: Context) = File(ctx.filesDir, "offline")

    fun init(activity: Activity, enabled: Boolean) {
        on = enabled
        val d = storeDir(activity).apply { mkdirs() }
        dir = d
        cache.evictAll()
        bgExecutor.execute {
            runCatching { d.listFiles()?.forEach { if (it.name.endsWith(".tmp")) it.delete() } }
            runCatching { tidy(d) }
        }
    }

    private fun tidy(d: File) {
        val bodies = d.listFiles { f -> f.name.endsWith(".body") } ?: return
        var sum = bodies.sumOf { it.length() }
        if (sum <= MAX_TOTAL) return
        val now = System.currentTimeMillis()
        for ((used, body) in bodies.map { it.lastModified() to it }.sortedBy { it.first }) {
            if (sum <= MAX_TOTAL * 8 / 10 || now - used < KEEP_MS) break
            val k = body.name.removeSuffix(".body")
            sum -= body.length()
            cache.remove(k)
            File(d, "$k.json").delete()
            body.delete()
        }
        android.util.Log.i("Wrappli", "offline copies tidied: ${sum / 1024 / 1024} MB left")
    }

    /** Memory runs low: what was read is read from the disk again. */
    fun forget() = cache.evictAll()

    /** Total bytes kept on disk by [OfflineStore] for this app. */
    fun totalSize(ctx: Context): Long =
        storeDir(ctx).listFiles()?.sumOf { if (it.isFile && !it.name.endsWith(".tmp")) it.length() else 0L } ?: 0L

    /** Deletes all files kept by [OfflineStore] and clears its in-memory index. */
    fun clear(ctx: Context) {
        cache.evictAll()
        revalidating.clear()
        storeDir(ctx).listFiles()?.forEach { it.delete() }
    }

    private fun hasSpace(needed: Long): Boolean =
        runCatching { dir.usableSpace >= MIN_FREE_BYTES + needed.coerceAtLeast(0L) }.getOrDefault(false)

    private fun key(url: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xff
            out[i * 2] = HEX[b ushr 4]
            out[i * 2 + 1] = HEX[b and 15]
        }
        return String(out)
    }

    /** What is kept of one address: `<key>.body` and what the site said about it, `<key>.json`. */
    private class Copy(val name: String, val meta: JSONObject, val body: File) {
        private fun map(field: String): Map<String, String> =
            meta.optJSONObject(field)?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } }.orEmpty()

        private val mime = meta.optString("mime", "application/octet-stream")
        private val enc = meta.optString("enc").ifEmpty { null }
        /** Read once: a kept copy may be handed out many times. */
        private val headers by lazy { map("headers") }

        /** Where it came from in the end: another address when the site sent the request on. */
        val from: String = meta.optString("from").ifEmpty { meta.optString("url") }

        /** Copies from before this kept no date: never "still good", but asked for by their mark. */
        val http = HttpCopy(map("http").ifEmpty { headers }, meta.optLong("time"), map("vary"))

        /** A picture or a font: on a slow line the kept one is shown at once and asked about afterwards. Not a script or a
         *  style sheet: those of two versions of a page do not go together. */
        val isLook = mime.startsWith("image/") || mime.startsWith("font/") || mime.contains("font-")

        /** Null when the file is gone meanwhile (cleared): forgotten then, and the network is asked. */
        fun response(): WebResourceResponse? = runCatching {
            // When it was last used, once a day: [tidy] goes by it.
            val now = System.currentTimeMillis()
            if (now - body.lastModified() > DAY_MS) body.setLastModified(now)
            WebResourceResponse(mime, enc, 200, "OK", headers, body.inputStream())
        }.onFailure { cache.remove(name) }.getOrNull()

        /** The site said it has not changed: good again from now on, as long as it says. */
        fun stillGood(answer: Map<String, String>) {
            val updated = JSONObject(meta.toString())
                .put("time", System.currentTimeMillis())
                .put("http", JSONObject(HttpCopy.refreshed(map("http").ifEmpty { headers }, answer) as Map<*, *>))
            write(updated, name)
            cache.put(name, CacheEntry.Hit(Copy(name, updated, body)))
        }
    }

    private fun kept(k: String): Copy? {
        when (val entry = cache.get(k)) {
            is CacheEntry.Hit -> if (entry.copy.body.exists()) return entry.copy else cache.remove(k)
            is CacheEntry.Miss -> return null
            null -> Unit
        }
        val copy = runCatching {
            val meta = JSONObject(File(dir, "$k.json").takeIf { it.exists() }?.readText() ?: return@runCatching null)
            val body = File(dir, "$k.body")
            if (!body.exists() || (meta.has("size") && meta.getLong("size") != body.length())) null else Copy(k, meta, body)
        }.getOrNull()
        cache.put(k, if (copy != null) CacheEntry.Hit(copy) else CacheEntry.Miss)
        return copy
    }

    /** Whole or not at all: the same file may be read for another request meanwhile. */
    private fun replace(name: String, bytes: ByteArray, length: Int = bytes.size) {
        val tmp = File.createTempFile(name, ".tmp", dir)
        try {
            FileOutputStream(tmp).use { it.write(bytes, 0, length) }
            if (!tmp.renameTo(File(dir, name))) tmp.delete()
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun write(meta: JSONObject, name: String) = replace("$name.json", meta.toString().toByteArray())

    private fun buildMeta(
        url: String, from: String, mime: String, enc: String?, size: Long,
        headers: Map<String, String>, http: Map<String, String>, reqHeaders: Map<String, String>,
    ): JSONObject = JSONObject()
        .put("url", url)
        .put("from", from)
        .put("mime", mime)
        .put("enc", enc ?: "")
        .put("size", size)
        .put("time", System.currentTimeMillis())
        .put("headers", JSONObject(headers as Map<*, *>))
        .put("http", JSONObject(http as Map<*, *>))
        .put("vary", JSONObject(HttpCopy.varyOf(http["vary"], reqHeaders) as Map<*, *>))

    private fun commitMeta(k: String, meta: JSONObject) {
        write(meta, k)
        val body = File(dir, "$k.body")
        if (body.exists()) cache.put(k, CacheEntry.Hit(Copy(k, meta, body)))
    }

    fun intercept(request: WebResourceRequest, online: Boolean, urlString: String? = null): WebResourceResponse? {
        if (!on || request.method != "GET") return null
        val url = urlString ?: request.url.toString()
        if (!url.startsWith("http")) return null
        val headers = request.requestHeaders.orEmpty()
        if (headers.keys.any { it.equals("Range", true) }) return null
        val k = key(url)
        var copy = kept(k)
        val now = System.currentTimeMillis()
        // Sent on to another address: the site may send it elsewhere now (signed in or out), so it is asked.
        val good = copy != null && copy.from == url && copy.http.fresh(now, request.isForMainFrame, reloading, headers)
        if (!online) return copy?.response()
        // A copy whose file is gone is dropped: asking "only if changed" about it could get no file back.
        if (good) {
            copy?.response()?.let { return it }
            copy = null
        }
        // Stale-while-revalidate for assets only (never main pages, never private/authenticated requests).
        val stale = copy
        if (!request.isForMainFrame && stale != null && stale.from == url &&
            (stale.http.staleWhileRevalidate(now, request.isForMainFrame, reloading, headers) || SlowLine.slow && stale.isLook && stale.http.goodEnough(now, reloading, headers))) {
            val response = stale.response()
            if (response == null) {
                copy = null
            } else {
                if (revalidating.add(url)) {
                    val reqCopy = HashMap(headers)
                    bgExecutor.execute {
                        try {
                            fetchAndKeep(k, url, reqCopy, stale, isMainFrame = false, background = true)
                        } catch (_: Exception) {
                        } finally {
                            revalidating.remove(url)
                        }
                    }
                }
                return response
            }
        }
        // The network is there but the site does not answer: its copy, as without a connection.
        return try { fetchAndKeep(k, url, headers, copy, request.isForMainFrame) } catch (_: Exception) { copy?.response() }
    }

    private val KEEP_HEADERS = setOf(
        "access-control-allow-origin", "access-control-allow-credentials",
        "access-control-allow-headers", "access-control-allow-methods", "access-control-expose-headers",
        "content-disposition", "content-security-policy",
        "cross-origin-opener-policy", "cross-origin-embedder-policy", "cross-origin-resource-policy",
        "cache-control", "last-modified", "etag",
    )
    /** What [HttpCopy] decides by. */
    private val HTTP_HEADERS = setOf("cache-control", "date", "expires", "age", "etag", "last-modified", "vary")

    /** Done with an answer of which nothing more is read: the connection stays for the next request, a new one costs up to
     *  three trips to the site. */
    private fun letGo(c: HttpURLConnection) {
        runCatching { (c.errorStream ?: c.inputStream)?.close() }.onFailure { c.disconnect() }
    }

    private fun fetchAndKeep(
        k: String,
        url: String,
        reqHeaders: Map<String, String>,
        copy: Copy?,
        isMainFrame: Boolean,
        background: Boolean = false,
    ): WebResourceResponse? {
        var u = URL(url); var hops = 0
        var c: HttpURLConnection
        val cookies = CookieManager.getInstance()
        // Not when the page itself asks "only if it changed": the answer is then the page's to read.
        val conditions = if (copy == null || reqHeaders.keys.any { it.startsWith("If-", true) }) emptyMap() else copy.http.conditions(reqHeaders)
        while (true) {
            c = (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 30000; instanceFollowRedirects = false
                // (a name and password or a key are for the site that was asked, not for one that it sends on to)
                val first = URL(url)
                val same = u.host.equals(first.host, true) && u.protocol.equals(first.protocol, true)
                reqHeaders.forEach { (k, v) -> if (!k.equals("Accept-Encoding", true) && (same || !k.equals("Authorization", true))) setRequestProperty(k, v) }
                if (u.toString() == copy?.from) conditions.forEach { (k, v) -> setRequestProperty(k, v) }
                cookies.getCookie(u.toString())?.let { setRequestProperty("Cookie", it) }
                // Scripts, styles and the like come some 15-20% smaller this way. Pages do not ask for it: what a site sends
                // bit by bit is to be shown so, and answers that go on for long (chats) are among the rest.
                if (!isMainFrame && PACKS.containsMatchIn(u.path.orEmpty())) setRequestProperty("Accept-Encoding", "br, gzip")
            }
            c.headerFields.forEach { (k, v) -> if (k != null && k.equals("Set-Cookie", true)) v.forEach { cookies.setCookie(u.toString(), it) } }
            val rc = c.responseCode
            if (rc in 300..399 && rc != 304) {
                val loc = c.getHeaderField("Location")
                // Main-frame redirects: hand control back to WebView so the URL updates and
                // shouldOverrideUrlLoading (OAuth callbacks, app handoffs) runs, without a second HTTP request.
                if (isMainFrame && !background && !loc.isNullOrBlank()) {
                    val target = runCatching { URL(u, loc) }.getOrNull()
                    if (target != null && (target.protocol.equals("http", true) || target.protocol.equals("https", true))) {
                        cookies.flush()
                        letGo(c)
                        val resolved = target.toString()
                        val jsUrl = JSONObject.quote(resolved).replace("</", "<\\/")
                        val htmlUrl = resolved.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
                        val html = "<!doctype html><meta charset=utf-8><script>location.replace($jsUrl);</script><noscript><meta http-equiv=\"refresh\" content=\"0;url=$htmlUrl\"></noscript>"
                        return WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf("cache-control" to "no-store"), ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
                    }
                }
                if (hops++ < 6 && !loc.isNullOrBlank()) {
                    u = URL(u, loc); letGo(c); continue
                }
            }
            break
        }
        val code = c.responseCode
        fun answer(names: Set<String>): Map<String, String> = buildMap {
            c.headerFields.forEach { (k, v) -> if (k != null && k.lowercase() in names && v.isNotEmpty()) put(k.lowercase(), v.joinToString(", ")) }
        }
        if (code == 304 && copy != null && conditions.isNotEmpty()) {
            letGo(c)
            runCatching { copy.stillGood(answer(HTTP_HEADERS)) }
            return if (background) null else copy.response()
        }
        // The site wants a name and password: only the engine's own request can ask for them ([HttpSignIn]).
        if (code == 401 && c.getHeaderField("WWW-Authenticate") != null) { letGo(c); return null }
        val type = c.contentType ?: "application/octet-stream"
        val mime = type.substringBefore(';').trim()
        val enc = CHARSET.find(type)?.groupValues?.get(1)?.trim()
        val headers = answer(KEEP_HEADERS)
        if (code != 200) {
            if (background) { letGo(c); return null }
            val body = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
            return WebResourceResponse(mime, enc, code, c.responseMessage?.ifBlank { null } ?: "Status", headers, ByteArrayInputStream(body))
        }
        if (mime.startsWith("video/") || mime.startsWith("audio/") || mime == "text/event-stream") {
            if (background) { c.disconnect(); return null }
            val conn = c
            val stream = object : FilterInputStream(conn.inputStream) {
                override fun close() = try { super.close() } finally { conn.disconnect() }
            }
            return WebResourceResponse(mime, enc, 200, "OK", headers, stream)
        }
        // Android unpacks only what it asked for itself. The length told is that of the packed file: its end is told by the packing.
        val packing = c.contentEncoding?.trim()?.lowercase()?.takeIf { it == "br" || it == "gzip" }
        val expectedLength = if (packing != null) -1L else c.contentLengthLong
        val http = answer(HTTP_HEADERS)
        val finalFrom = u.toString()
        val input = when (packing) {
            "br" -> org.brotli.dec.BrotliInputStream(c.inputStream)
            "gzip" -> java.util.zip.GZIPInputStream(c.inputStream, 16 * 1024)
            else -> c.inputStream
        }
        fun streaming(prefix: ByteArray, length: Int) = StreamingCacheInputStream(
            prefix, length, input, c, k, url, finalFrom, mime, enc, expectedLength, headers, http, reqHeaders,
        )
        // No older copy to fall back to: nothing to wait for, the page gets the bytes as they come.
        if (copy == null && !background) return WebResourceResponse(mime, enc, 200, "OK", headers, streaming(ByteArray(0), 0))
        val buf = ByteArray(16 * 1024)
        val initial = Buffer()
        var eof = false
        try {
            // Someone waits for it: shown as it comes, not when all of it is there (8 seconds for 1 MB at 1 Mbit/s).
            val enough = if (background) STREAM_THRESHOLD else BEGUN
            while (initial.size() <= enough) {
                val n = input.read(buf)
                if (n < 0) { eof = true; break }
                if (n > 0) initial.write(buf, 0, n)
            }
        } catch (e: Exception) {
            runCatching { input.close() }
            c.disconnect()
            throw e
        }
        val length = initial.size()
        if (eof) {
            runCatching { input.close() }
            val complete = expectedLength < 0L || length.toLong() == expectedLength
            if (complete && hasSpace(length.toLong())) runCatching {
                replace("$k.body", initial.bytes, length)
                commitMeta(k, buildMeta(url, finalFrom, mime, enc, length.toLong(), headers, http, reqHeaders))
            }
            return if (background) null else WebResourceResponse(mime, enc, 200, "OK", headers, initial.stream())
        }
        // More to come: stream to disk incrementally so RAM stays bounded.
        val stream = streaming(initial.bytes, length)
        if (background) {
            stream.use { s -> while (s.read(buf) >= 0) Unit }
            return null
        }
        return WebResourceResponse(mime, enc, 200, "OK", headers, stream)
    }

    /**
     * Streams a response to WebView while teeing bytes into a `.tmp` file (large ones, and any with no older copy).
     * Disk errors or low device space abort caching silently without interrupting the page.
     * The `.tmp` file is atomically committed only when EOF is reached with matching length.
     */
    private class StreamingCacheInputStream(
        private var prefix: ByteArray?,
        private val prefixLength: Int,
        private val upstream: InputStream,
        private val conn: HttpURLConnection,
        private val k: String,
        private val url: String,
        private val finalFrom: String,
        private val mime: String,
        private val enc: String?,
        private val expectedLength: Long,
        private val headers: Map<String, String>,
        private val http: Map<String, String>,
        private val reqHeaders: Map<String, String>,
    ) : InputStream() {
        private var prefixPos = 0
        private var tmpFile: File? = null
        private var tmpOut: BufferedOutputStream? = null
        private var written = 0L
        private var lastSpaceCheck = 0L
        private var eofReached = false
        private var closed = false
        private val one = ByteArray(1)

        init {
            val initial = prefix!!
            val canSave = (expectedLength < 0L || expectedLength <= MAX_FILE) &&
                hasSpace(if (expectedLength > 0L) expectedLength else prefixLength.toLong())
            if (canSave) {
                runCatching {
                    val f = File.createTempFile("$k.body.", ".tmp", dir)
                    val out = BufferedOutputStream(FileOutputStream(f), 32 * 1024)
                    out.write(initial, 0, prefixLength)
                    tmpFile = f
                    tmpOut = out
                    written = prefixLength.toLong()
                    lastSpaceCheck = written
                }.onFailure { abortTmp() }
            }
        }

        private fun abortTmp() {
            runCatching { tmpOut?.close() }
            tmpOut = null
            runCatching { tmpFile?.delete() }
            tmpFile = null
        }

        private fun commitIfComplete() {
            val out = tmpOut ?: return
            val f = tmpFile ?: return
            tmpOut = null
            tmpFile = null
            runCatching {
                out.flush()
                out.close()
                val ok = written <= MAX_FILE && (expectedLength < 0L || written == expectedLength)
                if (ok && f.renameTo(File(dir, "$k.body"))) {
                    commitMeta(k, buildMeta(url, finalFrom, mime, enc, written, headers, http, reqHeaders))
                } else {
                    f.delete()
                }
            }.onFailure { f.delete() }
        }

        override fun read(): Int {
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val p = prefix
            if (p != null) {
                val avail = prefixLength - prefixPos
                if (avail > 0) {
                    val take = minOf(len, avail)
                    System.arraycopy(p, prefixPos, b, off, take)
                    prefixPos += take
                    if (prefixPos >= prefixLength) prefix = null
                    return take
                }
                prefix = null
            }
            val n = try {
                upstream.read(b, off, len)
            } catch (e: Exception) {
                abortTmp()
                throw e
            }
            if (n < 0) {
                eofReached = true
                commitIfComplete()
                return -1
            }
            if (n > 0) {
                written += n
                val out = tmpOut
                if (out != null) {
                    val spaceOk = written <= MAX_FILE && (written - lastSpaceCheck < 1024 * 1024 || hasSpace(0L).also { lastSpaceCheck = written })
                    if (!spaceOk) abortTmp()
                    else runCatching { out.write(b, off, n) }.onFailure { abortTmp() }
                }
                // All that was announced is here: kept, whether or not the reader asks once more.
                if (expectedLength >= 0L && written >= expectedLength) commitIfComplete()
            }
            return n
        }

        override fun close() {
            if (closed) return
            closed = true
            prefix = null
            if (!eofReached) abortTmp()
            runCatching { upstream.close() }
            // Read to its end, the connection is used again for the next file; what was given up on is ended.
            if (!eofReached && (expectedLength < 0L || written < expectedLength)) runCatching { conn.disconnect() }
        }
    }
}

/** Instant start: the last screen shown at once at the next start, until the page has drawn. */
class InstantStart(private val activity: Activity, private val enabled: Boolean) {
    private val file = File(activity.filesDir, "last-screen.jpg")
    private var cover: ImageView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { hide() }

    fun show(root: ViewGroup) {
        if (!enabled || !file.exists()) return
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val bmp = runCatching { BitmapFactory.decodeFile(file.path, opts) }.getOrNull() ?: return
        cover = ImageView(activity).apply {
            setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY
            isClickable = false
        }
        root.addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        handler.postDelayed(timeout, 8000)
    }

    /** The page has drawn: the picture fades out. */
    fun hide() {
        val c = cover ?: return
        cover = null
        handler.removeCallbacks(timeout)
        c.animate().alpha(0f).setDuration(150).withEndAction { (c.parent as? ViewGroup)?.removeView(c) }.start()
    }

    /** Keeps what [web] shows now (half size), for the next start. */
    fun keep(web: View) {
        if (!enabled) { file.delete(); return }
        if (web.width == 0 || web.height == 0) return
        val w = (web.width / 2).coerceAtLeast(1)
        val h = (web.height / 2).coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val loc = IntArray(2); web.getLocationInWindow(loc)
        val rect = android.graphics.Rect(loc[0], loc[1], loc[0] + web.width, loc[1] + web.height)
        val ok = runCatching {
            PixelCopy.request(activity.window, rect, bmp, { result ->
                if (result != PixelCopy.SUCCESS) {
                    bmp.recycle()
                    return@request
                }
                saveExecutor.execute {
                    try {
                        val tmp = File(file.path + ".tmp")
                        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 70, it) }
                        if (!tmp.renameTo(file)) tmp.delete()
                    } catch (_: Exception) {
                    } finally {
                        bmp.recycle()
                    }
                }
            }, Handler(Looper.getMainLooper()))
        }.isSuccess
        if (!ok) bmp.recycle()
    }

    companion object {
        private val saveExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "wrappli-instant").apply { isDaemon = true }
        }
    }
}
