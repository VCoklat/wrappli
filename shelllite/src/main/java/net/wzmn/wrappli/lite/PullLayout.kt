package net.wzmn.wrappli.lite

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ProgressBar
import kotlin.math.abs
import kotlin.math.min

/** Pull down at the top of the page to load it again (the framework has no such view of its own). */
class PullLayout(context: Context, private val web: WebView) : FrameLayout(context) {
    var on = true
    var onRefresh: () -> Unit = {}

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val spinner = ProgressBar(context).apply { visibility = View.GONE }
    private var downX = 0f
    private var downY = 0f
    private var possible = false
    private var pulling = false

    init {
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val size = (40 * density).toInt()
        addView(spinner, LayoutParams(size, size, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    }

    fun done() {
        spinner.visibility = View.GONE
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                pulling = false
                possible = on && web.scrollY == 0
                if (possible) askPage(e.x, e.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> possible = false
            MotionEvent.ACTION_MOVE -> {
                val dy = e.y - downY
                // A little past the touch slop, so the page's answer (askPage) is in first.
                if (possible && dy > slop * 3 && dy > 2 * abs(e.x - downX) && web.scrollY == 0) pulling = true
            }
        }
        return pulling
    }

    /** A list inside the page that is scrolled down, or a map that takes drags, keeps the gesture. */
    @Suppress("DEPRECATION")
    private fun askPage(x: Float, y: Float) {
        val scale = web.scale.takeIf { it > 0f } ?: density
        web.evaluateJavascript(
            "(function(x,y){var e=document.elementFromPoint(x,y);while(e){if(e.scrollTop>0)return 1;" +
                "var s=window.getComputedStyle(e);if(s.touchAction==='none'||s.overscrollBehaviorY==='contain'||" +
                "s.overscrollBehaviorY==='none')return 1;e=e.parentElement}return window.pageYOffset>0?1:0})(${x / scale},${y / scale})",
        ) { if (it == "1") possible = false }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!pulling) return super.onTouchEvent(e)
        val distance = (e.y - downY) / 2
        val needed = 80 * density
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                spinner.visibility = View.VISIBLE
                spinner.translationY = min(distance, needed) - spinner.height / 2f
                spinner.alpha = (distance / needed).coerceIn(0.2f, 1f)
            }
            MotionEvent.ACTION_UP -> {
                pulling = false
                if (distance >= needed) onRefresh() else done()
            }
            MotionEvent.ACTION_CANCEL -> {
                pulling = false
                done()
            }
        }
        return true
    }
}
