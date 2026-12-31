package net.wzmn.wrappli.webmanifest

/**
 * The user agent the apps send. WebView's default has two extra markers, `; wv` and
 * `Version/4.0`, and sites treat it as a lesser browser: Gmail serves its old basic HTML version,
 * Facebook sends story links to its Android app. It also names the phone model and the full
 * version, which Chrome stopped sending.
 *
 * Instead: Chrome's own reduced form, as Chromium browsers send it (checked 2026-11-28:
 * `Mozilla/5.0 (Linux; Android 10; K) … Chrome/151.0.0.0 Mobile Safari/537.36`), with the
 * WebView's own major version, so sites see the engine they really get.
 */
object UserAgents {
    /** How an app presents itself to sites (per app, "Advanced" in the manager). */
    const val MODE_CHROME = "chrome"
    /** Android's WebView default, untouched (`; wv`, "Android WebView" brand). */
    const val MODE_WEBVIEW = "webview"
    /** Chrome on a Windows computer, in every place a site looks: for sites that run in no other browser. */
    const val MODE_COMPUTER = "computer"
    /** The user's own user agent string. */
    const val MODE_CUSTOM = "custom"

    /** Sites that open in Chrome on a computer, and not or only in part in Chrome on Android (2026-12-30). */
    private val COMPUTER_ONLY = listOf(
        "goodnotes.com",
        // On a phone it stops after three videos and asks for its app; its page for a computer does not, and fits a narrow screen.
        "tiktok.com",
    )

    /** The mode an app of [host] uses: the user's own choice, except that plain Chrome becomes a computer's for [COMPUTER_ONLY]. */
    fun modeFor(mode: String, host: String?): String {
        val h = host?.lowercase() ?: return mode
        return if (mode == MODE_CHROME && COMPUTER_ONLY.any { h == it || h.endsWith(".$it") }) MODE_COMPUTER else mode
    }

    /** Chrome on Windows, with the engine's own version. */
    fun computerLike(webViewDefault: String): String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${majorVersion(webViewDefault) ?: "140"}.0.0.0 Safari/537.36"

    /** The engine's major version in a WebView user agent, e.g. "143". */
    fun majorVersion(userAgent: String): String? = Regex("""Chrome/(\d+)""").find(userAgent)?.groupValues?.get(1)

    /** Chrome on a computer, with the same version: what a site shows a computer (its full site, not the mobile one). */
    fun desktopLike(webViewDefault: String): String {
        val major = Regex("""Chrome/(\d+)""").find(webViewDefault)?.groupValues?.get(1) ?: "140"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }

    fun chromeLike(webViewDefault: String): String {
        val major = Regex("""Chrome/(\d+)""").find(webViewDefault)?.groupValues?.get(1) ?: return webViewDefault
        return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36"
    }
}
