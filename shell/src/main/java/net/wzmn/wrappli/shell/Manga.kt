package net.wzmn.wrappli.shell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Manga chapters kept for reading offline: the page's pictures, in reading order, saved in the
 * app's own storage (one folder per chapter), read in [MangaActivity] without a connection.
 */
object Manga {
    fun root(ctx: Context) = File(ctx.filesDir, "manga").apply { mkdirs() }

    /** The page's pictures in order, wherever lazy-loading sites keep their address. */
    const val COLLECT = """(function(){
  var seen = {}, out = [];
  document.querySelectorAll('img').forEach(function(i){
    var s = i.getAttribute('data-src') || i.getAttribute('data-lazy-src') || i.getAttribute('data-original') || i.getAttribute('data-url') || i.currentSrc || i.src || '';
    s = s.trim(); if (!s || s.indexOf('data:') === 0) return;
    try { s = new URL(s, location.href).href; } catch(e){ return; }
    var w = i.naturalWidth || i.width, h = i.naturalHeight || i.height;
    var big = (w >= 300 && h >= 300) || i.clientWidth >= 0.6 * innerWidth;
    if (!big || seen[s]) return; seen[s] = 1; out.push(s);
  });
  return JSON.stringify({ title: document.title, pictures: out });
})()"""

    /** Saves the pictures [json] (from [COLLECT]) of the page at [pageUrl]; tells how it went. */
    fun save(activity: Activity, json: String?, pageUrl: String, userAgent: String) {
        val o = runCatching { JSONObject(JSONArray("[$json]").getString(0)) }.getOrNull()
        val pics = o?.optJSONArray("pictures")
        if (pics == null || pics.length() == 0) { toast(activity, activity.getString(R.string.manga_none)); return }
        val title = o.optString("title").ifBlank { pageUrl }
        val dir = File(root(activity), safe(title)).apply { mkdirs() }
        toast(activity, activity.getString(R.string.manga_saving, pics.length()))
        Thread {
            val cookies = CookieManager.getInstance().getCookie(pageUrl)
            var ok = 0
            val names = mutableListOf<String>()
            for (i in 0 until pics.length()) {
                val src = pics.getString(i)
                val name = "%03d".format(i + 1) + ext(src)
                val f = File(dir, name)
                val done = f.length() > 0 || runCatching {
                    var url = URL(src); var hops = 0
                    var c: HttpURLConnection
                    while (true) {
                        c = (url.openConnection() as HttpURLConnection).apply {
                            connectTimeout = 15000; readTimeout = 30000; instanceFollowRedirects = false
                            setRequestProperty("User-Agent", userAgent)
                            setRequestProperty("Referer", pageUrl)
                            setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*")
                            if (cookies != null && url.host == URL(pageUrl).host) setRequestProperty("Cookie", cookies)
                        }
                        if (c.responseCode in 300..399 && hops++ < 5) { url = URL(url, c.getHeaderField("Location")); c.disconnect(); continue }
                        break
                    }
                    if (c.responseCode != 200) error("HTTP ${c.responseCode}")
                    c.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
                    true
                }.getOrDefault(false)
                if (done) { ok++; names += name }
            }
            File(dir, "chapter.json").writeText(JSONObject().put("title", title).put("url", pageUrl)
                .put("pictures", JSONArray(names)).put("saved", System.currentTimeMillis()).toString())
            File(dir, "index.html").writeText(chapterPage(title, names))
            toast(activity, activity.getString(R.string.manga_saved, ok, pics.length()))
        }.start()
    }

    private fun ext(src: String): String {
        val p = src.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return if (p in setOf("jpg", "jpeg", "png", "webp", "gif", "avif")) ".$p" else ".jpg"
    }

    private fun safe(n: String) = n.replace(Regex("[^\\p{L}\\p{N} ._-]"), " ").trim().take(120).ifEmpty { "chapter" }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private const val STYLE = "<meta name=viewport content='width=device-width,initial-scale=1'><style>body{margin:0;background:#111;color:#eee;font:16px sans-serif}" +
        "img{display:block;width:100%;height:auto}a{color:#9cf;display:block;padding:14px 16px;border-bottom:1px solid #333;text-decoration:none}h1{font-size:18px;padding:12px 16px;margin:0}</style>"

    private fun chapterPage(title: String, names: List<String>) =
        "<!doctype html><html><head><meta charset=utf-8><title>${esc(title)}</title>$STYLE</head><body><a href='../index.html'>‹ ${esc(title)}</a>" +
            names.joinToString("") { "<img loading=lazy src='$it'>" } + "<a href='../index.html'>‹</a></body></html>"

    /** The list of kept chapters, newest first. */
    fun listPage(ctx: Context): String {
        val chapters = root(ctx).listFiles().orEmpty().mapNotNull { d ->
            runCatching { JSONObject(File(d, "chapter.json").readText()) to d.name }.getOrNull()
        }.sortedByDescending { it.first.optLong("saved") }
        val items = chapters.joinToString("") { (o, dir) ->
            "<a href='${esc(android.net.Uri.encode(dir))}/index.html'>${esc(o.optString("title"))} <small>(${o.optJSONArray("pictures")?.length() ?: 0})</small></a>"
        }
        return "<!doctype html><html><head><meta charset=utf-8>$STYLE</head><body><h1>${esc(ctx.getString(R.string.manga_saved_chapters))}</h1>" +
            items.ifEmpty { "<p style='padding:16px'>${esc(ctx.getString(R.string.manga_empty))}</p>" } + "</body></html>"
    }

    private fun toast(a: Activity, t: String) = Handler(Looper.getMainLooper()).post { Toast.makeText(a, t, Toast.LENGTH_LONG).show() }
}

/** Reads kept chapters, offline: files served from the app's storage, nothing from the network. */
class MangaActivity : Activity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Manga.root(this)
        File(root, "index.html").writeText(Manga.listPage(this))
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/manga/", WebViewAssetLoader.InternalStoragePathHandler(this, root))
            .build()
        web = WebView(this).apply {
            settings.javaScriptEnabled = false
            settings.allowFileAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    loader.shouldInterceptRequest(request.url)
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    request.url.host != "appassets.androidplatform.net"
            }
        }
        setContentView(web)
        web.loadUrl("https://appassets.androidplatform.net/manga/index.html")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, MangaActivity::class.java))
    }
}
