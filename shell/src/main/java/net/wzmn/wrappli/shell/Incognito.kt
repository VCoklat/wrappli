package net.wzmn.wrappli.shell

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import java.io.File

/**
 * Incognito (the app's setting): nothing the sites keep outlives a run of the app. Wiped when the
 * app opens anew (also after Android ended it while it was away, so nothing is left over from a run
 * that never closed properly) and when it is closed: cookies and sign-ins, the sites' storage
 * (local storage, IndexedDB, their offline copies and service workers), the cache, saved HTTP
 * sign-ins and form entries. Not when the screen is only made again (a restored page, a new language).
 */
object Incognito {
    fun wipe(web: WebView?) {
        CookieManager.getInstance().apply {
            removeAllCookies(null)
            flush()
        }
        WebStorage.getInstance().deleteAllData()
        runCatching {
            WebViewDatabase.getInstance(web?.context ?: return@runCatching).apply {
                clearHttpAuthUsernamePassword()
                @Suppress("DEPRECATION") clearFormData()
            }
        }
        // This fork's own copies on disk: offline pages and the instant-start picture.
        web?.context?.filesDir?.let {
            File(it, "offline").deleteRecursively()
            File(it, "last-screen.jpg").delete()
        }
        web?.clearCache(true)
        web?.clearHistory()
    }
}
