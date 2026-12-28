package net.wzmn.wrappli.shell

import android.os.SystemClock
import android.util.Log

/**
 * The engine draws all the app's pages in a process of its own, which Android stops when memory runs
 * out (or which crashes on a page). Unless every WebView says it can go on, the whole app is closed:
 * so all of them always say so. The app's screen is then made again, with its page and history.
 *
 * When it happens again soon after, the page itself is too much for the phone, and loading it at once would
 * never end: the next screen comes without the page, and says so, with a button that loads it ([takeTrouble]).
 * Until version 0.1.14.60 the app was closed then, which on phones with little memory happened often.
 */
object RendererGone {
    private const val TOGETHER_MS = 2_000L
    private const val AGAIN_MS = 30_000L
    private var at = 0L
    private var trouble = false

    /** It stopped at least once in this run: videos start as on mobile data from now on ([Efficiency.light]). */
    @Volatile var tight = false
        private set

    /** Always true: the app goes on. All WebViews hear of it, one after the other. */
    fun survive(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (at != 0L && now - at < TOGETHER_MS) return true
        if (at != 0L && now - at < AGAIN_MS) trouble = true
        at = now
        tight = true
        Log.w("Wrappli", "the page's process is gone" + if (trouble) " again: the page waits for a tap" else ": the page is opened again")
        Extensions.startOver()
        return true
    }

    /** Once, for the screen that is made after it stopped again: true when the page is not to be loaded by itself. */
    fun takeTrouble(): Boolean = trouble.also { trouble = false }
}
