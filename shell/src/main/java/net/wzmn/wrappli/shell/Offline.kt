package net.wzmn.wrappli.shell

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.webkit.ServiceWorkerController
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * "Keep a copy for offline use" and "Offline only" ([ShellConfig.offlineCopy], [ShellConfig.offlineOnly]).
 *
 * The copy is the engine's own HTTP cache, which the app fills anyway while it is used: no store
 * of our own. With the copy kept, a page that fails for want of a connection is loaded again from
 * that cache ([WebSettings.LOAD_CACHE_ELSE_NETWORK]), and back online the app goes on as before.
 * Offline only never goes to the network ([WebSettings.LOAD_CACHE_ONLY]), service workers included.
 * Not covered: live connections (WebSocket), and what a site marks "no-store" is not in the cache.
 */
class Offline(private val context: Context, private val config: () -> ShellConfig) {
    // Weak: a pop-up's page is dropped when it closes.
    private val webs = java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebView, Boolean>())
    private var fromCache = false
    private var watching: ConnectivityManager.NetworkCallback? = null

    fun attach(web: WebView) {
        webs += web
        if (config().offlineCopy && !online()) fromCache = true
        apply(web)
    }

    private fun mode(): Int {
        val c = config()
        return when {
            c.offlineOnly -> WebSettings.LOAD_CACHE_ONLY
            c.offlineCopy && fromCache -> WebSettings.LOAD_CACHE_ELSE_NETWORK
            else -> WebSettings.LOAD_DEFAULT
        }
    }

    private fun apply(web: WebView) {
        val m = mode()
        runCatching { web.settings.cacheMode = m }
        runCatching { ServiceWorkerController.getInstance().serviceWorkerWebSettings.cacheMode = m }
        if (m == WebSettings.LOAD_CACHE_ELSE_NETWORK) watchNetwork() else stopWatching()
    }

    /**
     * A main page failed. True when the copy takes over: the page is loaded again from the cache,
     * and the error screen is not shown.
     */
    fun onLoadError(web: WebView, url: Uri, description: String?): Boolean {
        val c = config()
        if (!c.offlineCopy || c.offlineOnly || fromCache) return false
        val d = description.orEmpty()
        val noConnection = !online() || NO_CONNECTION.any { d.contains(it) }
        if (!noConnection) return false
        fromCache = true
        webs.toList().forEach(::apply)
        web.post { web.loadUrl(url.toString()) }
        return true
    }

    /** Back online: everything goes to the network again (the page shown stays as it is). */
    private fun watchNetwork() {
        if (watching != null) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        // Android names the current network at once: with one there (a firewall blocking the app),
        // only a network that comes back after a loss counts.
        var lost = !online()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) { lost = true }
            override fun onAvailable(network: Network) {
                if (!lost) return
                webs.firstOrNull()?.post {
                    if (watching !== this) return@post
                    fromCache = false
                    webs.toList().forEach(::apply)
                }
            }
        }
        if (runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess) watching = cb
    }

    private fun stopWatching() {
        val cb = watching ?: return
        watching = null
        runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    fun close() { stopWatching(); webs.clear() }

    private fun online(): Boolean = runCatching {
        context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
    }.getOrDefault(true)

    companion object {
        private val NO_CONNECTION = listOf(
            "INTERNET_DISCONNECTED", "NETWORK_CHANGED", "NAME_NOT_RESOLVED", "NAME_RESOLUTION",
            "ADDRESS_UNREACHABLE", "TIMED_OUT", "CONNECTION_REFUSED", "CONNECTION_RESET",
            "CONNECTION_CLOSED", "CONNECTION_FAILED", "PROXY_CONNECTION_FAILED", "NETWORK_ACCESS_DENIED",
        )
    }
}
