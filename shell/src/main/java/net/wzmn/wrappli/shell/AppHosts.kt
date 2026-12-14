package net.wzmn.wrappli.shell

import android.content.Context
import android.util.Log
import net.wzmn.wrappli.webmanifest.HostPatterns
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Hosts the app opens as its own besides its site's: those the user added in Wrappli, and those
 * the site names in its manifest (`scope_extensions`, [HostPatterns]). A host the site names
 * counts only once its own `/.well-known/web-app-origin-association` names this app; it is
 * checked the first time the app meets the host, and again after a week.
 */
class AppHosts(context: Context, private val config: () -> ShellConfig) {
    private val prefs = context.getSharedPreferences("wrappli", Context.MODE_PRIVATE)
    private val checking = ConcurrentHashMap.newKeySet<String>()

    /** Named by the user or the site: links to it from other apps open here. */
    fun named(host: String?): Boolean {
        val c = config()
        return HostPatterns.any(c.userHosts, host) || HostPatterns.any(c.siteHosts, host)
    }

    /** Opened as the app's own (a new window there is a screen of the app, not the pop-up). */
    fun isOwn(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        val c = config()
        if (h == c.startUrl.host?.lowercase()) return true
        if (HostPatterns.any(c.userHosts, h)) return true
        if (!HostPatterns.any(c.siteHosts, h)) return false
        val known = prefs.getString(KEY + h, null)
        val at = prefs.getLong(KEY_AT + h, 0)
        if (known == null || System.currentTimeMillis() - at > RECHECK_MS) check(h)
        return known == "1"
    }

    /** A page of [host] was shown: confirms it ahead of its first new window. */
    fun visited(host: String?) {
        if (host != null) isOwn(host)
    }

    private fun check(host: String) {
        if (!checking.add(host)) return
        val origin = config().startUrl.toString()
        thread(name = "wrappli-origin-association") {
            try {
                val ok = fetch(HostPatterns.associationUrl(host))?.let { HostPatterns.associationNames(it, origin) }
                // No answer at all (offline): ask again next time, keep what was known.
                if (ok != null) prefs.edit().putString(KEY + host, if (ok) "1" else "0").putLong(KEY_AT + host, System.currentTimeMillis()).apply()
                Log.i(TAG, "origin association $host: $ok")
            } finally {
                checking.remove(host)
            }
        }
    }

    /** The file's text; "" when the host answers without one; null when it could not be reached. */
    private fun fetch(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        conn.setRequestProperty("Accept", "application/json")
        try {
            if (conn.responseCode != 200) ""
            else conn.inputStream.use { net.wzmn.wrappli.webmanifest.LinkDomains.readAtMost(it, 64 * 1024) }.decodeToString()
        } finally {
            conn.disconnect()
        }
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val TAG = "Wrappli"
        const val KEY = "originAssociation:"
        const val KEY_AT = "originAssociationAt:"
        const val RECHECK_MS = 7 * 24 * 60 * 60 * 1000L
    }
}
