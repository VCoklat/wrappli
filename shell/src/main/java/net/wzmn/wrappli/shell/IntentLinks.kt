package net.wzmn.wrappli.shell

import android.content.Intent
import android.net.Uri

/**
 * `intent://…#Intent;…;S.browser_fallback_url=…;end` links, which sites use to open their own
 * Android app (Facebook sends story links there when it sees an in-app browser). Like Chrome
 * without that app, we go to the link's fallback web address instead, in this app. The intent
 * itself is only read, never started.
 */
object IntentLinks {
    private val NAGGING = listOf("tiktok.com", "facebook.com", "instagram.com", "reddit.com", "shopee.co.id")

    /** Sites that send people to the app store for their own app, also when they only swiped: who reads them here has chosen. */
    fun toStore(url: Uri, pageHost: String?): Boolean {
        val page = pageHost?.lowercase() ?: return false
        if (NAGGING.none { Efficiency.matchesHost(page, it) }) return false
        val host = url.host?.lowercase().orEmpty()
        return url.scheme.equals("market", true) || host == "play.google.com" || host == "apps.apple.com" || Efficiency.matchesHost(host, "onelink.me")
    }

    fun fallback(url: Uri): String? = try {
        Intent.parseUri(url.toString(), Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")
            ?.takeIf { it.startsWith("https://", ignoreCase = true) }
    } catch (_: Exception) {
        null
    }
}
