package net.wzmn.wrappli.shell

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebView
import java.net.URI

/**
 * VH Suite, on a PC of the user's own, makes pictures and manga pages smaller for a device that asks to be spared. A page
 * cannot send the header "Save-Data" with its pictures, so it is told by a cookie; only to addresses of a home network or of
 * Tailscale, never to a site on the internet.
 */
internal object OwnServer {
    private const val COOKIE = "hs-hemat"

    fun tell(ctx: Context, url: String?) {
        val host = url?.let { runCatching { URI(it).host }.getOrNull() }?.lowercase() ?: return
        if (!own(host)) return
        val wanted = Efficiency.metered(ctx) || SlowLine.slow
        val cookies = CookieManager.getInstance()
        val had = cookies.getCookie(url).orEmpty().split(';').any { it.trim() == "$COOKIE=1" }
        if (wanted == had) return
        cookies.setCookie(url, if (wanted) "$COOKIE=1; Path=/; Max-Age=86400; SameSite=Lax" else "$COOKIE=; Path=/; Max-Age=0")
    }

    /** The address whose pages are kept by a service worker of their own (Office, Chat, and others of VH Suite). */
    @Volatile private var worker: String? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wrappli", Context.MODE_PRIVATE)

    fun recall(ctx: Context) { worker = prefs(ctx).getString("ownWorker", null) }

    /** A page has loaded: does a worker look after it? Without one (a certificate that only this app accepts) it has not. */
    fun look(ctx: Context, web: WebView) {
        val at = web.url?.let(Uri::parse) ?: return
        if (!own(at.host?.lowercase() ?: return)) return
        web.evaluateJavascript("!!(navigator.serviceWorker&&navigator.serviceWorker.controller)") { said ->
            val now = at.encodedAuthority.takeIf { said == "true" }
            if (now == worker || now == null && worker != at.encodedAuthority) return@evaluateJavascript
            worker = now
            prefs(ctx).edit().apply { if (now == null) remove("ownWorker") else putString("ownWorker", now) }.apply()
        }
    }

    /**
     * Left to the browser engine: what such a page needs without a connection its worker keeps, so a second copy of it here
     * would only cost space, and the engine asks for many files over one connection where we need several.
     */
    fun keepsItself(url: Uri, online: Boolean) = online && worker != null && worker == url.encodedAuthority

    /** At home, or on the person's own VPN: no list knows it, and there is no ad to look for. */
    fun own(host: String): Boolean {
        if (host.endsWith(".ts.net") || host.endsWith(".local")) return true
        // (asked for every file of a page: a name is told from a number without taking it apart)
        if (host.isEmpty() || !host[host.length - 1].isDigit()) return false
        val p = host.split('.').map { it.toIntOrNull() ?: return false }
        if (p.size != 4) return false
        return p[0] == 10 || p[0] == 192 && p[1] == 168 || p[0] == 172 && p[1] in 16..31 || p[0] == 100 && p[1] in 64..127
    }
}
