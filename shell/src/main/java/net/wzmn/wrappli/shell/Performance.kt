package net.wzmn.wrappli.shell

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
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
import net.wzmn.wrappli.webmanifest.HttpCopy
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.WeakHashMap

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
    private val FONT_HOSTS = listOf("fonts.gstatic.com", "fonts.googleapis.com", "use.typekit.net", "p.typekit.net", "fonts.bunny.net", "use.fontawesome.com")
    private val FONT_EXT = Regex("\\.(woff2?|ttf|otf|eot)$", RegexOption.IGNORE_CASE)
    /** Icon fonts draw buttons; without them pages show empty boxes. */
    private val ICON_FONT = Regex("icon|awesome|material|symbol|glyph|fa-", RegexOption.IGNORE_CASE)

    private fun registrable(host: String) = host.split('.').takeLast(2).joinToString(".")

    fun intercept(request: WebResourceRequest, pageHost: String?): WebResourceResponse? {
        // A slow line spends seconds on a font, and until then its text is not seen.
        val blockFonts = blockFonts || Efficiency.on && SlowLine.slow
        if (request.isForMainFrame || (!blockFonts && !blockHeavy)) return null
        val url = request.url
        val host = url.host?.lowercase() ?: return null
        val path = url.path ?: ""
        if (blockFonts && !ICON_FONT.containsMatchIn(url.toString()) &&
            (FONT_EXT.containsMatchIn(path) || (FONT_HOSTS.any { host == it } && !path.contains("icon", true)))) return empty()
        if (blockHeavy && (pageHost == null || registrable(pageHost.lowercase()) != registrable(host))) {
            val hp = host + path
            if (HEAVY.any { h -> if (h.contains('/')) hp.startsWith(h) else host == h || host.endsWith(".$h") }) return empty()
        }
        return null
    }

    private fun empty() = WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /** Script animations at most __FPS__ frames a second (scrolling and video are drawn elsewhere). */
    private const val FPS = """
(function(){
  if (window.__wrappliFps) return; window.__wrappliFps = true;
  var raf = window.requestAnimationFrame && window.requestAnimationFrame.bind(window);
  if (!raf) return;
  var interval = 1000 / __FPS__, last = 0, queue = [], next = 0, all = {}, waiting = false;
  function run(t){
    var gap = t - last;
    if (gap < interval - 2) { setTimeout(function(){ raf(run); }, Math.max(0, interval - gap - 4)); return; }
    last = t; waiting = false;
    var q = queue; queue = [];
    for (var i = 0; i < q.length; i++) {
      var e = q[i]; delete all[e.id];
      if (e.off) continue;
      try { e.f(t); } catch (x) { setTimeout(function(){ throw x; }); }
    }
  }
  window.requestAnimationFrame = function(f){
    var e = { id: ++next, f: f, off: false }; all[e.id] = e; queue.push(e);
    if (!waiting) { waiting = true; raf(run); }
    return e.id;
  };
  window.cancelAnimationFrame = function(id){ var e = all[id]; if (e) { e.off = true; delete all[id]; } };
})();
"""

    /** Frames out of sight for a few seconds are emptied; back in sight, loaded again. */
    private const val FRAMES = """
(function(){
  if (window.top !== window || window.__wrappliFrames || !window.IntersectionObserver) return; window.__wrappliFrames = true;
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
  function watch(n){
    if (n.nodeType !== 1) return;
    if (n.tagName === 'IFRAME') io.observe(n);
    if (n.querySelectorAll) n.querySelectorAll('iframe').forEach(function(f){ io.observe(f); });
  }
  new MutationObserver(function(ms){ ms.forEach(function(m){ m.addedNodes.forEach(watch); }); })
    .observe(document.documentElement, { childList: true, subtree: true });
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
    private const val MAX = 80L * 1024 * 1024

    fun init(activity: Activity, enabled: Boolean) {
        on = enabled
        dir = File(activity.filesDir, "offline").apply { mkdirs() }
    }

    private fun key(url: String) = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    /** What is kept of one address: `<key>.body` and what the site said about it, `<key>.json`. */
    private class Copy(val name: String, val meta: JSONObject, val body: File) {
        private fun map(field: String): Map<String, String> =
            meta.optJSONObject(field)?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } }.orEmpty()

        /** Where it came from in the end: another address when the site sent the request on. */
        val from: String = meta.optString("from").ifEmpty { meta.optString("url") }

        /** Copies from before this kept no date: never "still good", but asked for by their mark. */
        val http = HttpCopy(map("http").ifEmpty { map("headers") }, meta.optLong("time"), map("vary"))

        fun response() = WebResourceResponse(meta.optString("mime", "application/octet-stream"), meta.optString("enc").ifEmpty { null },
            200, "OK", map("headers"), body.inputStream())

        /** The site said it has not changed: good again from now on, as long as it says. */
        fun stillGood(answer: Map<String, String>) = write(
            meta.put("time", System.currentTimeMillis()).put("http", JSONObject(HttpCopy.refreshed(map("http").ifEmpty { map("headers") }, answer) as Map<*, *>)), name)
    }

    private fun kept(url: String): Copy? = runCatching {
        val k = key(url)
        val meta = JSONObject(File(dir, "$k.json").takeIf { it.exists() }?.readText() ?: return null)
        val body = File(dir, "$k.body")
        if (!body.exists() || (meta.has("size") && meta.getLong("size") != body.length())) null else Copy(k, meta, body)
    }.getOrNull()

    /** Whole or not at all: the same file may be read for another request meanwhile. */
    private fun replace(name: String, bytes: ByteArray) {
        val tmp = File.createTempFile(name, ".tmp", dir)
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(File(dir, name))) tmp.delete()
    }

    private fun write(meta: JSONObject, name: String) = replace("$name.json", meta.toString().toByteArray())

    fun intercept(request: WebResourceRequest, online: Boolean): WebResourceResponse? {
        if (!on || request.method != "GET") return null
        val url = request.url.toString()
        if (!url.startsWith("http")) return null
        val headers = request.requestHeaders.orEmpty()
        if (headers.keys.any { it.equals("Range", true) }) return null
        val copy = kept(url)
        // Sent on to another address: the site may send it elsewhere now (signed in or out), so it is asked.
        val good = copy != null && copy.from == url && copy.http.fresh(System.currentTimeMillis(), request.isForMainFrame, reloading, headers)
        if (!online || good) return copy?.response()
        // The network is there but the site does not answer: its copy, as without a connection.
        return try { fetchAndKeep(url, headers, copy) } catch (_: Exception) { copy?.response() }
    }

    private val KEEP_HEADERS = setOf("access-control-allow-origin", "access-control-allow-credentials", "content-security-policy",
        "cross-origin-opener-policy", "cross-origin-embedder-policy", "cross-origin-resource-policy", "cache-control", "last-modified", "etag")
    /** What [HttpCopy] decides by. */
    private val HTTP_HEADERS = setOf("cache-control", "date", "expires", "age", "etag", "last-modified", "vary")

    private fun fetchAndKeep(url: String, reqHeaders: Map<String, String>, copy: Copy?): WebResourceResponse? {
        var u = URL(url); var hops = 0
        var c: HttpURLConnection
        val cookies = CookieManager.getInstance()
        // Not when the page itself asks "only if it changed": the answer is then the page's to read.
        val conditions = if (copy == null || reqHeaders.keys.any { it.startsWith("If-", true) }) emptyMap() else copy.http.conditions(reqHeaders)
        while (true) {
            c = (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 30000; instanceFollowRedirects = false
                reqHeaders.forEach { (k, v) -> if (!k.equals("Accept-Encoding", true)) setRequestProperty(k, v) }
                if (u.toString() == copy?.from) conditions.forEach { (k, v) -> setRequestProperty(k, v) }
                cookies.getCookie(u.toString())?.let { setRequestProperty("Cookie", it) }
            }
            c.headerFields["Set-Cookie"]?.forEach { cookies.setCookie(u.toString(), it) }
            // Redirects: followed here; the page sees the final answer (its address stays the asked one).
            if (c.responseCode in 300..399 && c.responseCode != 304 && hops++ < 6) {
                val loc = c.getHeaderField("Location") ?: break
                u = URL(u, loc); c.disconnect(); continue
            }
            break
        }
        val code = c.responseCode
        fun answer(names: Set<String>): Map<String, String> = buildMap {
            c.headerFields.forEach { (k, v) -> if (k != null && k.lowercase() in names && v.isNotEmpty()) put(k.lowercase(), v.joinToString(", ")) }
        }
        if (code == 304 && copy != null && conditions.isNotEmpty()) {
            runCatching { copy.stillGood(answer(HTTP_HEADERS)) }
            return copy.response()
        }
        val type = c.contentType ?: "application/octet-stream"
        val mime = type.substringBefore(';').trim()
        val enc = Regex("charset=([^;]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)?.trim()
        val headers = answer(KEEP_HEADERS)
        if (code != 200) {
            val body = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
            return WebResourceResponse(mime, enc, code, c.responseMessage?.ifBlank { null } ?: "Status", headers, ByteArrayInputStream(body))
        }
        if (mime.startsWith("video/") || mime.startsWith("audio/") || mime == "text/event-stream") {
            return WebResourceResponse(mime, enc, 200, "OK", headers, c.inputStream)
        }
        val body = c.inputStream.use { it.readBytes() }
        val k = key(url)
        if (body.size < MAX) runCatching {
            val http = answer(HTTP_HEADERS)
            replace("$k.body", body)
            write(JSONObject().put("url", url).put("from", u.toString()).put("mime", mime).put("enc", enc ?: "").put("size", body.size).put("time", System.currentTimeMillis())
                .put("headers", JSONObject(headers as Map<*, *>)).put("http", JSONObject(http as Map<*, *>))
                .put("vary", JSONObject(HttpCopy.varyOf(http["vary"], reqHeaders) as Map<*, *>)), k)
        }
        return WebResourceResponse(mime, enc, 200, "OK", headers, ByteArrayInputStream(body))
    }
}

/** Instant start: the last screen shown at once at the next start, until the page has drawn. */
class InstantStart(private val activity: Activity, private val enabled: Boolean) {
    private val file = File(activity.filesDir, "last-screen.jpg")
    private var cover: ImageView? = null

    fun show(root: ViewGroup) {
        if (!enabled || !file.exists()) return
        val bmp = runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() ?: return
        cover = ImageView(activity).apply {
            setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY
            isClickable = false
        }
        root.addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        Handler(Looper.getMainLooper()).postDelayed({ hide() }, 8000)
    }

    /** The page has drawn: the picture fades out. */
    fun hide() {
        val c = cover ?: return
        cover = null
        c.animate().alpha(0f).setDuration(150).withEndAction { (c.parent as? ViewGroup)?.removeView(c) }.start()
    }

    /** Keeps what [web] shows now (half size), for the next start. */
    fun keep(web: View) {
        if (!enabled) { file.delete(); return }
        if (web.width == 0 || web.height == 0) return
        val bmp = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
        val loc = IntArray(2); web.getLocationInWindow(loc)
        val rect = android.graphics.Rect(loc[0], loc[1], loc[0] + web.width, loc[1] + web.height)
        runCatching {
            PixelCopy.request(activity.window, rect, bmp, { result ->
                if (result != PixelCopy.SUCCESS) return@request
                Thread {
                    runCatching {
                        val small = Bitmap.createScaledBitmap(bmp, bmp.width / 2, bmp.height / 2, true)
                        val tmp = File(file.path + ".tmp")
                        tmp.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }
                        tmp.renameTo(file)
                    }
                }.start()
            }, Handler(Looper.getMainLooper()))
        }
    }
}
