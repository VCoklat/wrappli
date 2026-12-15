package net.wzmn.wrappli.shell

import android.annotation.SuppressLint
import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/**
 * The page menu while the header bar is hidden: a round button stuck to an edge of the page,
 * half of it showing, with three dots (across on the top and bottom edges, ⋮ on the sides).
 *
 * It starts at the bottom, in the middle. Drag it anywhere: it is a full circle under the finger, and on release it sticks to the
 * nearest edge, where it was let go along that edge. Each app remembers the place. On the top or
 * bottom edge it slides away while the page scrolls down and comes back when it scrolls up (see
 * [ScrollWatch]); on the sides it always stays.
 */
@SuppressLint("ClickableViewAccessibility")
class MenuTab(
    activity: Activity,
    color: Int?,
    private val prefs: SharedPreferences,
    onClick: (View) -> Unit,
) {
    enum class Edge { TOP, BOTTOM, LEFT, RIGHT }

    private val density = activity.resources.displayMetrics.density
    /** How far a finger moves before a press becomes a drag. */
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private val bg = (color ?: DEFAULT_COLOR) or 0xff000000.toInt()
    private val fg = if (isLight(bg)) 0xde000000.toInt() else 0xffffffff.toInt()

    /** Diameter. */
    val size = dp(56)
    private val r = size / 2f

    var edge: Edge = runCatching { Edge.valueOf(prefs.getString(KEY_EDGE, null) ?: "") }.getOrDefault(Edge.BOTTOM)
        private set
    /** Where along the edge its center is, 0..1. */
    private var along = prefs.getFloat(KEY_ALONG, 0.5f)
    private var updateAvailable = false
    private var scrolledAway = false
    private var dragging = false

    val view: View = object : View(activity) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { setColor(bg) }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { setColor(fg) }
        private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { setColor(BADGE_COLOR) }

        override fun onDraw(canvas: Canvas) {
            canvas.drawCircle(r, r, r, fill)
            // The dots sit in the half that shows; in the middle while dragged.
            val shift = if (dragging || isFocused) 0f else r * 0.42f
            val (cx, cy) = when (edge) {
                Edge.TOP -> r to r + shift
                Edge.BOTTOM -> r to r - shift
                Edge.LEFT -> r + shift to r
                Edge.RIGHT -> r - shift to r
            }
            val upright = !dragging && (edge == Edge.LEFT || edge == Edge.RIGHT)
            val step = 7.5f * density
            for (i in -1..1) {
                if (upright) canvas.drawCircle(cx, cy + i * step, 2.6f * density, dot)
                else canvas.drawCircle(cx + i * step, cy, 2.6f * density, dot)
            }
            if (updateAvailable) {
                val (bx, by) = if (upright) cx + 6 * density to cy - 14 * density else cx + 16 * density to cy - 6 * density
                canvas.drawCircle(bx, by, 4 * density, badge)
            }
        }
    }.apply {
        contentDescription = activity.getString(R.string.page_menu)
        elevation = 6 * density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) = outline.setOval(0, 0, v.width, v.height)
        }
        setOnClickListener { onClick(it) }
        // On a TV the remote comes to it only through [reveal]; otherwise it would take the page's focus.
        isFocusable = false
        TvRemote.markFocus(this, 0xff2f7df6.toInt())
        setOnFocusChangeListener { v, on ->
            if (!on) v.isFocusable = false
            v.invalidate()
            place(animate = true)
        }
        setOnTouchListener(Drag())
        // Placed by translation from the parent's top-left corner; follow the parent's size.
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                (v.parent as View).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (!dragging) place(animate = false) }
            }
            override fun onViewDetachedFromWindow(v: View) = Unit
        })
    }

    private inner class Drag : View.OnTouchListener {
        private var downX = 0f; private var downY = 0f
        private var startX = 0f; private var startY = 0f

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = v.translationX; startY = v.translationY
                    v.animate().cancel()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && abs(dx) + abs(dy) > slop) {
                        dragging = true
                        // The press so far was not a tap.
                        val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        v.onTouchEvent(cancel); cancel.recycle()
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        v.invalidate()
                    }
                    if (dragging) {
                        val p = v.parent as View
                        v.translationX = (startX + dx).coerceIn(-r, p.width - r)
                        v.translationY = (startY + dy).coerceIn(-r, p.height - r)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                    dragging = false
                    stick()
                    return true
                }
            }
            // Not a drag: the normal press and click.
            return if (dragging) true else v.onTouchEvent(e)
        }
    }

    /** After a drag: to the nearest edge, where it was let go along it. */
    private fun stick() {
        val p = view.parent as View
        val w = p.width.toFloat(); val h = p.height.toFloat()
        val cx = view.translationX + r; val cy = view.translationY + r
        edge = listOf(Edge.LEFT to cx, Edge.RIGHT to w - cx, Edge.TOP to cy, Edge.BOTTOM to h - cy).minBy { it.second }.first
        along = if (edge == Edge.TOP || edge == Edge.BOTTOM) cx / w else cy / h
        scrolledAway = false
        prefs.edit().putString(KEY_EDGE, edge.name).putFloat(KEY_ALONG, along).apply()
        view.invalidate()
        place(animate = true)
    }

    /** Moves to its place on its edge (or out of sight, while scrolled away). */
    private fun place(animate: Boolean) {
        val p = view.parent as? View ?: return
        val w = p.width.toFloat(); val h = p.height.toFloat()
        if (w == 0f || h == 0f) return
        val len = if (edge == Edge.TOP || edge == Edge.BOTTOM) w else h
        // Keep clear of the corners.
        val margin = (size * 0.9f / len).coerceAtMost(0.5f)
        val a = along.coerceIn(margin, 1 - margin) * len
        val away = if (scrolledAway) r + 8 * density else 0f
        val (x, y) = when (edge) {
            Edge.TOP -> a - r to -r - away
            Edge.BOTTOM -> a - r to h - r + away
            Edge.LEFT -> -r to a - r
            Edge.RIGHT -> w - r to a - r
        }
        // With the remote on it, all of it shows, a little off its edge.
        val out = if (view.isFocused) r + 10 * density else 0f
        val ox = when (edge) { Edge.LEFT -> out; Edge.RIGHT -> -out; else -> 0f }
        val oy = when (edge) { Edge.TOP -> out; Edge.BOTTOM -> -out; else -> 0f }
        view.animate().cancel()
        if (animate) {
            view.animate().translationX(x + ox).translationY(y + oy).alpha(if (scrolledAway) 0f else 1f)
                .setDuration(200).setInterpolator(DecelerateInterpolator()).start()
        } else {
            view.translationX = x + ox; view.translationY = y + oy; view.alpha = if (scrolledAway) 0f else 1f
        }
        view.isClickable = !scrolledAway
    }

    /** The page scrolled up (or is at its top) or down. Only the top and bottom edges react. */
    fun onScroll(up: Boolean) {
        val away = !up && (edge == Edge.TOP || edge == Edge.BOTTOM)
        if (away == scrolledAway || dragging || view.isFocused) return
        scrolledAway = away
        place(animate = true)
    }

    /** Back in sight, also after the page scrolled it away, and ready for the remote to go to. */
    fun reveal() {
        scrolledAway = false
        view.isFocusable = true
        place(animate = true)
    }

    fun setUpdateAvailable(on: Boolean) {
        updateAvailable = on
        view.contentDescription = view.context.getString(if (on) R.string.page_menu_update else R.string.page_menu)
        view.invalidate()
    }

    fun setActive(on: Boolean) {
        view.visibility = if (on) View.VISIBLE else View.GONE
        if (on) { scrolledAway = false; place(animate = false) }
    }

    private fun dp(v: Int) = (v * density).toInt()

    private fun isLight(color: Int): Boolean {
        val r = (color shr 16) and 0xff; val g = (color shr 8) and 0xff; val b = color and 0xff
        return (0.299 * r + 0.587 * g + 0.114 * b) > 160
    }

    companion object {
        /** The button's color when the site names none. */
        const val DEFAULT_COLOR = 0xff37474f.toInt()
        /** Material 3 "error", the usual badge color. */
        const val BADGE_COLOR = 0xffb3261e.toInt()
        const val KEY_EDGE = "menuButtonEdge"
        const val KEY_ALONG = "menuButtonAlong"
    }
}
