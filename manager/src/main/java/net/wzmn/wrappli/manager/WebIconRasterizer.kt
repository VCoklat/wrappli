package net.wzmn.wrappli.manager

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.wzmn.wrappli.webmanifest.IconRasterScript
import kotlin.coroutines.resume

/**
 * Draws icons Android cannot decode (SVG) with a hidden WebView. The blank page is given the
 * icon's own origin, so the canvas may be read back (same-origin image).
 */
object WebIconRasterizer {
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun rasterize(context: Context, iconUrl: String): ByteArray? = withContext(Dispatchers.Main) {
        val icon = Uri.parse(iconUrl)
        if (!icon.scheme.equals("https", true) || icon.authority.isNullOrEmpty()) return@withContext null
        val web = WebView(context)
        try {
            web.settings.apply {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                if (android.os.Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = false
            }
            val loaded = CompletableDeferred<Unit>()
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) { loaded.complete(Unit) }
            }
            web.loadDataWithBaseURL("https://${icon.authority}/", "<!doctype html><title></title>", "text/html", "utf-8", null)
            withTimeoutOrNull(5_000) { loaded.await() } ?: return@withContext null
            web.evaluateJavascript(IconRasterScript.start(iconUrl), null)
            repeat(40) {
                delay(250)
                when (val r = IconRasterScript.result(evaluate(web, IconRasterScript.POLL))) {
                    is IconRasterScript.Result.Png -> return@withContext r.bytes
                    IconRasterScript.Result.Failed -> return@withContext null
                    IconRasterScript.Result.Pending -> Unit
                }
            }
            null
        } finally {
            web.destroy()
        }
    }

    private suspend fun evaluate(web: WebView, js: String): String? =
        suspendCancellableCoroutine { c -> web.evaluateJavascript(js) { c.resume(it) } }
}
