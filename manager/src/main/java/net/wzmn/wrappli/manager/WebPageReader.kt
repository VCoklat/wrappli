package net.wzmn.wrappli.manager

import android.annotation.SuppressLint
import android.content.Context
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import net.wzmn.wrappli.webmanifest.Json
import net.wzmn.wrappli.webmanifest.PageMarks
import kotlin.coroutines.resume

/**
 * Reads a page with a hidden WebView, for sites that refuse the manager's plain request: a
 * Cloudflare browser check answers Java's connection with "403 Just a moment..." (its TLS
 * handshake is not a browser's) but lets Chromium through after a few
 * seconds. The manifest and icons are then fetched by the page itself, with the cookie the
 * check gave it. No cookies are kept afterwards.
 */
class WebPageReader private constructor(private val web: WebView) {
    /** The page's address after redirects, and its HTML. */
    lateinit var url: String; private set
    lateinit var html: String; private set

    /** Fetches [url] from inside the page (same cookies); null on any failure. */
    suspend fun get(url: String, max: Int): ByteArray? = withContext(Dispatchers.Main) {
        val key = "__wrappliGet" + System.nanoTime()
        web.evaluateJavascript(
            """(function(){window.$key=null;fetch(${Json.write(url)},{credentials:'include'}).then(function(r){
                 if(!r.ok)throw 0;return r.arrayBuffer();}).then(function(b){
                 if(b.byteLength>$max)throw 0;var u=new Uint8Array(b),s='',i;
                 for(i=0;i<u.length;i+=32768)s+=String.fromCharCode.apply(null,u.subarray(i,i+32768));
                 window.$key='ok:'+btoa(s);}).catch(function(){window.$key='fail';});})()""",
            null,
        )
        repeat(60) {
            delay(250)
            val r = evaluate(web, "window.$key") ?: return@repeat
            val v = Json.parse(r) as? String ?: return@repeat
            if (v == "fail") return@withContext null
            if (v.startsWith("ok:")) return@withContext runCatching { Base64.decode(v.substring(3), Base64.DEFAULT) }.getOrNull()
        }
        null
    }

    fun close() {
        web.destroy()
        CookieManager.getInstance().removeAllCookies(null)
    }

    companion object {
        /** A real browser check (Cloudflare's) passes in a few seconds; past this it will not. */
        const val TIMEOUT_MS = 12_000L
        private const val ELSEWHERE_WAIT_MS = 5_000L

        /** Opens [url] and waits until it is past any browser check; null if it never is. */
        @SuppressLint("SetJavaScriptEnabled")
        suspend fun open(context: Context, url: String, userAgent: String): WebPageReader? = withContext(Dispatchers.Main) {
            val web = WebView(context)
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                if (android.os.Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = false
                userAgentString = userAgent
            }
            web.webViewClient = object : WebViewClient() {
                // https only: anything else would leave the site (or be http).
                @android.annotation.TargetApi(24)
                override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest) =
                    !request.url.scheme.equals("https", true)

                @Deprecated("Pre-API 24 fallback")
                override fun shouldOverrideUrlLoading(view: WebView, u: String) =
                    !android.net.Uri.parse(u).scheme.equals("https", true)
            }
            // Laid out, so the page runs as a visible one would (a check may wait for that).
            web.layout(0, 0, 1080, 1920)
            web.loadUrl(url)
            val reader = WebPageReader(web)
            val probe = """(function(){
                var q=function(s){try{return document.querySelector(s);}catch(e){return null;}};
                if(document.readyState!=='complete'||!location.href.startsWith('https://'))return null;
                var blocked=${Json.write(PageMarks.BOT_CHECK_SELECTORS)}.some(function(s){return !!q(s);})||${Json.write(PageMarks.BOT_CHECK_TITLES)}.some(function(t){return (document.title||'').trim().toLowerCase().indexOf(t)===0;});
                if(blocked)return null;
                return JSON.stringify({url:location.href,html:document.documentElement.outerHTML});})()"""
            val deadline = System.currentTimeMillis() + TIMEOUT_MS
            val host = android.net.Uri.parse(url).host
            // On another host (a check page elsewhere, or a sign-in page): give it a while to come
            // back by itself, then take it as it is (the caller knows it is elsewhere).
            var elsewhereSince = 0L
            while (System.currentTimeMillis() < deadline) {
                delay(500)
                val raw = evaluate(web, probe) ?: continue
                val text = Json.parse(raw) as? String ?: continue
                val page = runCatching { Json.parseObject(text) }.getOrNull() ?: continue
                val at = page["url"] as? String ?: continue
                if (!SiteFetcher.sameSite(android.net.Uri.parse(at).host, host)) {
                    if (elsewhereSince == 0L) elsewhereSince = System.currentTimeMillis()
                    if (System.currentTimeMillis() - elsewhereSince < ELSEWHERE_WAIT_MS) continue
                }
                reader.url = at
                reader.html = page["html"] as? String ?: continue
                return@withContext reader
            }
            Log.w("Wrappli", "$url: the hidden WebView did not get past the page in time")
            reader.close()
            null
        }

        private suspend fun evaluate(web: WebView, js: String): String? =
            suspendCancellableCoroutine { c -> web.evaluateJavascript(js) { c.resume(it?.takeIf { s -> s != "null" }) } }
    }
}
