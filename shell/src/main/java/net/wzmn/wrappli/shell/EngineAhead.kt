package net.wzmn.wrappli.shell

import android.content.Context
import android.webkit.WebSettings
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The web engine's code (over 100 MB) read in a thread of its own from the app's first moment, while the screen is being
 * made: by the time the page's view is made the engine is there, or nearly. Asking for its name is the one thing about it
 * that Android allows outside the main thread and that reads it whole.
 */
internal object EngineAhead {
    private val begun = AtomicBoolean()

    fun load(ctx: Context) {
        if (!begun.compareAndSet(false, true)) return
        Thread({ runCatching { WebSettings.getDefaultUserAgent(ctx) } }, "wrappli-engine").start()
    }
}
