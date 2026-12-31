package net.wzmn.wrappli.shell

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import java.util.Collections
import java.util.WeakHashMap

/**
 * An app that was left goes on with its page's timers: looking for news every few seconds, for as long as Android keeps it.
 * Five minutes after the last of its windows is gone they stop, unless something plays; back in front they go on at once.
 * (Not at once when it is left: a file may still be on its way up, and one often comes right back.)
 *
 * The WebView has one switch for all pages of an app, so the windows are counted.
 */
internal object BackgroundRest {
    private const val AFTER_MS = 5 * 60 * 1000L
    private val main = Handler(Looper.getMainLooper())
    private val shown: MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap())
    private var waiting: Runnable? = null

    /** No window of the app is in front. */
    val alone get() = shown.isEmpty()

    /** Call from `onStart`. */
    fun back(a: Activity, web: WebView) {
        shown += a
        waiting?.let(main::removeCallbacks)
        waiting = null
        web.resumeTimers()
    }

    /** Call from `onStop`. [still]: it may rest, asked again when it is time. */
    fun left(a: Activity, web: WebView, still: () -> Boolean) {
        shown -= a
        if (shown.isNotEmpty()) return
        waiting?.let(main::removeCallbacks)
        waiting = Runnable {
            waiting = null
            if (shown.isEmpty() && still()) web.pauseTimers()
        }.also { main.postDelayed(it, AFTER_MS) }
    }
}
