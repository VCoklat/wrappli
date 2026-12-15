package net.wzmn.wrappli.shell

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View

/**
 * Full screen with room left for the camera ([ShellConfig.cameraSpace]): the strip above the page
 * (the root's padding) is black, the app's color, or the color at the top of the page. For the
 * page's color the screen itself is read (a one-pixel row just under the strip), so it is the
 * color the user sees: darkened pages and pictures included. Read after loads and scrolls, at
 * most a few times a second.
 */
class CameraStrip(private val activity: Activity, private val root: View, private val config: ShellConfig, private val appColor: Int) {
    private val main = Handler(Looper.getMainLooper())
    private val on get() = config.fullScreen && config.cameraSpace.isNotEmpty()
    private val followsPage get() = on && config.cameraSpace == PAGE
    private var shown: Int? = null

    /** The strip's color before anything is read. */
    fun start() {
        if (!on) return
        set(when (config.cameraSpace) {
            BLACK -> BLACK_COLOR
            // The app's color: the same as the menu button's (also until the page's is read).
            else -> appColor or 0xff000000.toInt()
        })
        sampleSoon()
    }

    /** The page loaded, moved or scrolled: read its top again in a moment (and once more later, for late parts). */
    fun sampleSoon() {
        if (!followsPage) return
        main.removeCallbacks(sample); main.removeCallbacks(again)
        main.postDelayed(sample, 250)
        main.postDelayed(again, 1500)
    }

    private val again = Runnable { sample.run() }

    private val sample = Runnable {
        val top = root.paddingTop
        val w = root.width
        if (top <= 0 || w <= 0 || activity.isFinishing || activity.isDestroyed) return@Runnable
        val loc = IntArray(2).also(root::getLocationInWindow)
        val y = loc[1] + top + 1
        val bmp = Bitmap.createBitmap(w, 1, Bitmap.Config.ARGB_8888)
        runCatching {
            PixelCopy.request(activity.window, Rect(loc[0], y, loc[0] + w, y + 1), bmp, { result ->
                if (result == PixelCopy.SUCCESS) mostCommon(bmp)?.let(::set)
                bmp.recycle()
            }, main)
        }.onFailure { bmp.recycle() }
    }

    /** The color most of the row has (a logo or a button in the middle does not count). */
    private fun mostCommon(b: Bitmap): Int? {
        val px = IntArray(b.width).also { b.getPixels(it, 0, b.width, 0, 0, b.width, 1) }
        return px.asIterable().groupingBy { it or 0xff000000.toInt() }.eachCount().maxByOrNull { it.value }?.key
    }

    private fun set(color: Int) {
        if (shown == color) return
        shown = color
        root.setBackgroundColor(color)
    }

    companion object {
        const val PAGE = "page"
        const val BLACK = "black"
        private const val BLACK_COLOR = 0xff000000.toInt()
    }
}
