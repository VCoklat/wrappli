package net.wzmn.wrappli.shell

import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import net.wzmn.wrappli.webmanifest.UserAgents

/**
 * How the app's pages present themselves: as Chrome on Android, not as an in-app WebView.
 *
 * Three places say "WebView": the `X-Requested-With` header (below), the user agent string (`; wv`, `Version/4.0`, see [UserAgents]) and
 * the client hints, `navigator.userAgentData` and the `Sec-CH-UA` headers, whose brand list
 * starts with "Android WebView". Gmail still served its old basic version with the first fixed;
 * the brands become Chromium's own (as Chromium browsers send), with the
 * engine's real version. Both come from the phone's WebView at run time.
 */
object Identity {
    /** The page's user agent, for the app's own requests on the site's behalf (service worker scripts). */
    @Volatile var userAgent: String? = null
        private set

    fun apply(w: WebView, config: ShellConfig) {
        try { set(w, config) } finally { remember(w) }
    }

    /** After the desktop site's user agent is set on top. */
    fun remember(w: WebView) { userAgent = w.settings.userAgentString }

    private fun set(w: WebView, config: ShellConfig) {
        val desktop = config.desktop
        when (config.userAgentMode) {
            // Android's own: nothing changes.
            UserAgents.MODE_WEBVIEW -> return
            UserAgents.MODE_CUSTOM -> {
                config.userAgentCustom?.let { w.settings.userAgentString = it }
                return
            }
        }
        val default = WebSettings.getDefaultUserAgent(w.context)
        if (!desktop) w.settings.userAgentString = UserAgents.chromeLike(default)
        // WebView adds `X-Requested-With: <package name>` to every request; Chrome never does.
        // It named the app to every site, and Gmail still served its basic version with it.
        val noHeader = WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)
        if (noHeader) {
            runCatching { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(w.settings, emptySet()) }
                .onFailure { android.util.Log.w("Wrappli", "X-Requested-With: $it") }
        }
        android.util.Log.i("Wrappli", "identity: X-Requested-With removable=$noHeader, metadata=${WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)}")
        val major = UserAgents.majorVersion(default) ?: return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        try {
            val current = WebSettingsCompat.getUserAgentMetadata(w.settings)
            val brands = listOf(
                UserAgentMetadata.BrandVersion.Builder().setBrand("Chromium").setMajorVersion(major).setFullVersion("$major.0.0.0").build(),
                UserAgentMetadata.BrandVersion.Builder().setBrand("Not A(Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build(),
            )
            WebSettingsCompat.setUserAgentMetadata(
                w.settings,
                UserAgentMetadata.Builder(current)
                    .setBrandVersionList(brands)
                    .setFullVersion("$major.0.0.0")
                    .setModel("")
                    .setMobile(!desktop)
                    .setPlatform(if (desktop) "Linux" else "Android")
                    .build(),
            )
        } catch (_: Exception) {
            // Older WebView: only the user agent string changes.
        }
    }
}
