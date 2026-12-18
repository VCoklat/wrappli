package net.wzmn.wrappli.shell

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.widget.FrameLayout

/**
 * Full-screen video (the site's "full screen" button, `requestFullscreen()`): the WebView hands
 * over a view, shown here over everything, black behind, system bars hidden (a swipe from the
 * edge shows them for a moment), the screen kept on, and turned to landscape. Back leaves it.
 */
class Fullscreen(
    private val activity: Activity,
    /** The whole app is set to full screen: the bars stay hidden after a video leaves it. */
    private val appFullScreen: () -> Boolean = { false },
    /** In the app's full screen, the navigation bar stays (only the status bar is hidden). */
    private val appKeepsNavigation: () -> Boolean = { false },
    private val keepVisible: () -> Boolean = { false },
    /** "" auto (by the video's shape), "landscape" always, "system" as the phone is turned. */
    private val orientationMode: () -> String = { "" },
    /** Asks the page for the full-screen video's width and height (null: not known). */
    private val videoSize: ((Pair<Int, Int>?) -> Unit) -> Unit = { it(null) },
    private val onChange: () -> Unit,
) {
    private var rotate: android.widget.ImageButton? = null
    private val hideRotate = Runnable { rotate?.animate()?.alpha(0f)?.withEndAction { rotate?.visibility = View.GONE }?.setDuration(250)?.start() }

    private fun showRotate() {
        val b = rotate ?: return
        b.removeCallbacks(hideRotate)
        b.animate().cancel(); b.visibility = View.VISIBLE; b.alpha = 1f
        b.postDelayed(hideRotate, 3000)
    }

    private fun isLandscapeNow() =
        activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    /** The rotate button: portrait to landscape and back, by the sensor, whatever the setting chose. */
    private fun toggleOrientation() {
        activity.requestedOrientation = if (isLandscapeNow()) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        showRotate()
    }

    private fun chooseOrientation(holder: View) {
        when (orientationMode()) {
            "system" -> Unit
            "landscape" -> activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> {
                // By the video's shape: upright videos (Shorts, Reels) stay portrait. Until the page
                // answers (or if it cannot), landscape after a moment, as before.
                var decided = false
                val fallback = Runnable { if (!decided && view === holder) { decided = true; activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE } }
                holder.postDelayed(fallback, 700)
                videoSize { size ->
                    holder.post {
                        if (decided || view !== holder) return@post
                        decided = true; holder.removeCallbacks(fallback)
                        activity.requestedOrientation = if (size != null && size.second > size.first)
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                }
            }
        }
    }
    private var view: View? = null
    private var callback: WebChromeClient.CustomViewCallback? = null
    private var orientationBefore = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    val isOn: Boolean get() = view != null

    /** The view on screen now (null: none), for the floating window. */
    val shown: View? get() = view

    /**
     * Holds the video's view. With "keep playing in the background" it never hears that its window was
     * hidden, as [ShellWebView] does for the page: the engine pauses a hidden video, so one in full
     * screen (or floating) stopped when the screen was turned off.
     */
    private inner class Holder : FrameLayout(activity) {
        override fun dispatchWindowVisibilityChanged(visibility: Int) =
            super.dispatchWindowVisibilityChanged(if (keepVisible()) View.VISIBLE else visibility)

        /** A touch anywhere brings the rotate button back for a moment; the video still gets it. */
        override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) showRotate()
            return false
        }
    }

    fun show(v: View, cb: WebChromeClient.CustomViewCallback) {
        if (view != null) { cb.onCustomViewHidden(); return }
        val holder = Holder()
        holder.fitsSystemWindows = false
        // The activity handles orientation changes itself (configChanges), so the video's view is
        // not recreated: lay it out again at the new size whenever the window changes.
        holder.addOnLayoutChangeListener { h, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) h.post {
                (h as ViewGroup).getChildAt(0)?.requestLayout(); h.requestLayout(); h.invalidate()
                if (view === h) setBars(visible = false)
            }
        }
        holder.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        view = holder; callback = cb
        orientationBefore = activity.requestedOrientation
        // SENSOR_*: the screen follows the phone's sensor even with the rotation lock on.
        chooseOrientation(holder)
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            activity.window.attributes = activity.window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val decor = activity.window.decorView as FrameLayout
        holder.setBackgroundColor(0xff000000.toInt())
        decor.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val d = activity.resources.displayMetrics.density
        rotate = android.widget.ImageButton(activity).apply {
            setImageResource(R.drawable.ic_screen_rotation)
            contentDescription = activity.getString(R.string.rotate_screen)
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x80000000.toInt()) }
            val pad = (10 * d).toInt(); setPadding(pad, pad, pad, pad)
            setOnClickListener { toggleOrientation() }
        }
        holder.addView(rotate, FrameLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt(), android.view.Gravity.TOP or android.view.Gravity.END).apply {
            val m = (24 * d).toInt(); setMargins(m, m, m, m)
        })
        showRotate()
        setBars(visible = false)
        // Again once it is on screen: hiding before the view is attached does not always hold.
        holder.post { if (view === holder) setBars(visible = false) }
        onChange()
    }

    /** Leaves full screen, from Back or when the page asks. */
    fun hide() {
        val v = view ?: return
        view = null
        rotate?.removeCallbacks(hideRotate); rotate = null
        (activity.window.decorView as FrameLayout).removeView(v)
        (v as ViewGroup).removeAllViews()
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setBars(visible = !appFullScreen(), keepNavigation = appKeepsNavigation())
        activity.requestedOrientation = orientationBefore
        callback?.onCustomViewHidden()
        callback = null
        onChange()
    }

    /**
     * Android's status and navigation bars shown, or hidden until a swipe from the edge shows them
     * for a moment. With [keepNavigation] only the status bar is hidden: the navigation bar stays,
     * so the back gesture does not bring the bars back.
     */
    @Suppress("DEPRECATION")
    fun setBars(visible: Boolean, keepNavigation: Boolean = false) {
        val w = activity.window
        // The older flags too: they also hide the bars on every version.
        w.decorView.systemUiVisibility = when {
            visible -> View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            keepNavigation -> View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            else -> View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val c = w.decorView.windowInsetsController ?: w.insetsController ?: return
            if (visible) c.show(WindowInsets.Type.systemBars())
            else {
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (keepNavigation) {
                    c.show(WindowInsets.Type.navigationBars())
                    c.hide(WindowInsets.Type.statusBars())
                } else c.hide(WindowInsets.Type.systemBars())
            }
        }
    }
}
