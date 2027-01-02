package net.wzmn.wrappli.shell

import android.app.Activity
import android.net.TrafficStats
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.webkit.WebView
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * An app that was left goes on with its page's timers: looking for news every few seconds, for as long as Android keeps it.
 * A minute after the last of its windows is gone they stop, unless something plays; back in front they go on at once.
 * (Not at once when it is left: one often comes right back. While a file is on its way up they go on, five minutes at most.)
 *
 * The WebView has one switch for all pages of an app, so the windows are counted.
 */
internal object BackgroundRest {
    private const val AFTER_MS = 60 * 1000L
    private const val MOST_MS = 5 * 60 * 1000L
    /** More than this sent in a minute: a file, not questions for news. */
    private const val A_FILE = 200_000L
    private const val AWAY_MS = 2000L
    private val main = Handler(Looper.getMainLooper())
    private val shown: MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap())
    private var waiting: Runnable? = null
    private var leftAt = 0L
    private var came = false
    private var resting = false
    private var borrowed = 0

    /** No window of the app is in front. */
    val alone get() = shown.isEmpty()

    /** Call from `onStart`. */
    fun back(a: Activity, web: WebView) {
        if (shown.isEmpty()) came = came || leftAt == 0L || SystemClock.elapsedRealtime() - leftAt >= AWAY_MS
        shown += a
        waiting?.let(main::removeCallbacks)
        waiting = null
        resting = false
        web.resumeTimers()
    }

    /** All pages of the app rest now. */
    fun rest(web: WebView) {
        resting = true
        if (borrowed == 0) web.pauseTimers()
    }

    /** A page that works unseen for a moment (a push message, an icon): its timers are everybody's, so they all go on … */
    fun borrow(web: WebView) { borrowed++; web.resumeTimers() }

    /** … until it is done. Call before the page is destroyed. */
    fun giveBack(web: WebView) {
        if (borrowed > 0) borrowed--
        if (borrowed == 0 && resting && shown.isEmpty()) web.pauseTimers()
    }

    /** Whether one came back to the app from elsewhere since this was asked last: not from a dialog, or another window of it. */
    fun returned() = came.also { came = false }

    /** Call from `onStop`. [still]: it may rest, asked again when it is time. */
    fun left(a: Activity, web: WebView, still: () -> Boolean) {
        shown -= a
        if (shown.isNotEmpty()) return
        leftAt = SystemClock.elapsedRealtime()
        waiting?.let(main::removeCallbacks)
        // (a page that is gone by then is not held on to)
        val page = WeakReference(web)
        var before = sent()
        waiting = object : Runnable {
            override fun run() {
                waiting = null
                if (shown.isNotEmpty() || !still()) return
                val now = sent()
                if (now - before > A_FILE && SystemClock.elapsedRealtime() - leftAt < MOST_MS) {
                    before = now
                    waiting = this
                    main.postDelayed(this, AFTER_MS)
                } else page.get()?.let(::rest)
            }
        }.also { main.postDelayed(it, AFTER_MS) }
    }

    private fun sent() = TrafficStats.getUidTxBytes(Process.myUid())
}
