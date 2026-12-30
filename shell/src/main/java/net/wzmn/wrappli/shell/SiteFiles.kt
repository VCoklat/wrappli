package net.wzmn.wrappli.shell

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature

/**
 * More room for what sites let the engine keep: icons, menus, fonts, scripts. The engine's own measure (20 MB on many
 * phones) is soon full with Instagram, Facebook and YouTube, whose menus are then fetched again at every start. Kept by
 * the engine itself and not by us, so its compiled scripts and faster connections stay in use. Only what a site says may
 * be kept; Android may still empty it when the phone is full.
 */
internal object SiteFiles {
    private const val MB = 1024L * 1024
    private const val ROOM = 200 * MB
    /** With less than this free, the engine's own measure. */
    private const val FREE = 2048 * MB
    private const val LATER_MS = 5000L
    private var asked = false

    /** Call when a page is shown: the engine remembers it, so it may wait until the start is over. */
    fun makeRoom(ctx: Context) {
        if (asked) return
        asked = true
        val app = ctx.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            // Throwable: an engine that says it can and cannot.
            runCatching {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) || !WebViewFeature.isFeatureSupported(WebViewFeature.HTTP_CACHE_MANAGER)) return@runCatching
                val cache = ProfileStore.getInstance().getOrCreateProfile(Profile.DEFAULT_PROFILE_NAME).httpCache
                val own = cache.defaultQuotaBytes
                val more = own < ROOM && app.cacheDir.usableSpace > FREE
                // Only when it changes: the engine works on the disk for it.
                if (more && cache.isUsingDefaultQuota) cache.setQuotaBytes(ROOM)
                else if (!more && !cache.isUsingDefaultQuota) cache.useDefaultQuota()
                Log.i("Wrappli", "room for site files: ${cache.quotaBytes / MB} MB (the engine's own measure: ${own / MB} MB)")
            }.onFailure { Log.w("Wrappli", "room for site files: $it") }
        }, LATER_MS)
    }
}
