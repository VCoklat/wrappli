package net.wzmn.wrappli.shell

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import net.wzmn.wrappli.webmanifest.PlainHttp
import java.io.ByteArrayInputStream

/**
 * Plain http to devices on the home network, for secure sites that talk to a home server
 * (a media server at http://192.168.x.x:<port>). Chrome allows that after its "local
 * network access" prompt; the WebView only has all-or-nothing mixed content modes. So with the
 * per-app setting on, the WebView allows mixed content ([android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW])
 * and [filter] refuses every http request that is not for a home network address.
 *
 * Gap: WebSocket connections (`ws://`) do not pass through `shouldInterceptRequest`, so with the
 * setting on they are not limited to the home network.
 */
object LocalNetwork {
    private val EMPTY = ByteArray(0)

    /** A refusal for http requests outside the home network; null = let it through. */
    fun filter(
        request: WebResourceRequest,
        host: String? = request.url.host,
        scheme: String? = request.url.scheme?.lowercase(),
    ): WebResourceResponse? {
        if (scheme != "http") return null
        if (isLocal(host)) return null
        return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(EMPTY))
    }

    /** Home network addresses: [PlainHttp.isLocal]. */
    fun isLocal(host: String?): Boolean = PlainHttp.isLocal(host)
}
