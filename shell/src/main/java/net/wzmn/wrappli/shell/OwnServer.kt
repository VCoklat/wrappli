package net.wzmn.wrappli.shell

import android.content.Context
import android.webkit.CookieManager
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

    private fun own(host: String): Boolean {
        if (host.endsWith(".ts.net") || host.endsWith(".local")) return true
        val p = host.split('.').map { it.toIntOrNull() ?: return false }
        if (p.size != 4) return false
        return p[0] == 10 || p[0] == 192 && p[1] == 168 || p[0] == 172 && p[1] in 16..31 || p[0] == 100 && p[1] in 64..127
    }
}
