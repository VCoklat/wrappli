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
 */
object OfflineStore {
    var on = false
    private lateinit var dir: File
    private const val MAX = 80L * 1024 * 1024

    fun init(activity: Activity, enabled: Boolean) {
        on = enabled
        dir = File(activity.filesDir, "offline").apply { mkdirs() }
    }

    private fun key(url: String) = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    fun intercept(request: WebResourceRequest, online: Boolean): WebResourceResponse? {
        if (!on || request.method != "GET") return null
        val url = request.url.toString()
        if (!url.startsWith("http")) return null
        val headers = request.requestHeaders.orEmpty()
        if (headers.keys.any { it.equals("Range", true) }) return null
        return if (online) runCatching { fetchAndKeep(url, headers) }.getOrNull() else fromDisk(url)
    }

    private fun fromDisk(url: String): WebResourceResponse? {
        val k = key(url)
        val meta = File(dir, "$k.json").takeIf { it.exists() } ?: return null
        val m = JSONObject(meta.readText())
        val h = mutableMapOf<String, String>()
        m.optJSONObject("headers")?.let { o -> o.keys().forEach { h[it] = o.getString(it) } }
        return WebResourceResponse(m.optString("mime", "application/octet-stream"), m.optString("enc").ifEmpty { null },
            200, "OK", h, File(dir, "$k.body").inputStream())
    }

    private val KEEP_HEADERS = setOf("access-control-allow-origin", "access-control-allow-credentials", "content-security-policy",
        "cross-origin-opener-policy", "cross-origin-embedder-policy", "cross-origin-resource-policy", "cache-control", "last-modified", "etag")

    private fun fetchAndKeep(url: String, reqHeaders: Map<String, String>): WebResourceResponse? {
        var u = URL(url); var hops = 0
        var c: HttpURLConnection
        val cookies = CookieManager.getInstance()
        while (true) {
            c = (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 30000; instanceFollowRedirects = false
                reqHeaders.forEach { (k, v) -> if (!k.equals("Accept-Encoding", true)) setRequestProperty(k, v) }
                cookies.getCookie(u.toString())?.let { setRequestProperty("Cookie", it) }
            }
            c.headerFields["Set-Cookie"]?.forEach { cookies.setCookie(u.toString(), it) }
            // Redirects: followed here; the page sees the final answer (its address stays the asked one).
            if (c.responseCode in 300..399 && hops++ < 6) {
                val loc = c.getHeaderField("Location") ?: break
                u = URL(u, loc); c.disconnect(); continue
            }
            break
        }
        val code = c.responseCode
        val type = c.contentType ?: "application/octet-stream"
        val mime = type.substringBefore(';').trim()
        val enc = Regex("charset=([^;]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)?.trim()
        val headers = mutableMapOf<String, String>()
        c.headerFields.forEach { (k, v) -> if (k != null && k.lowercase() in KEEP_HEADERS && v.isNotEmpty()) headers[k] = v.joinToString(", ") }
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
            File(dir, "$k.body").writeBytes(body)
            File(dir, "$k.json").writeText(JSONObject().put("url", url).put("mime", mime).put("enc", enc ?: "")
                .put("headers", JSONObject(headers as Map<*, *>)).toString())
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
