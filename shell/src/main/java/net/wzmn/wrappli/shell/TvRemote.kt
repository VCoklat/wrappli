package net.wzmn.wrappli.shell

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONArray

/**
 * Android TV: a pointer that the remote's arrows move over the screen, as TV browsers do, because
 * most sites are made for touch and a mouse and ignore the arrow keys.
 *
 * - Arrows move it, slowly at first and faster while held (fine aim, then quick travel).
 * - Pushed against an edge, the page (or the scrolling box under it) scrolls, through mouse-wheel
 *   events at the pointer, so inner boxes scroll as with a mouse.
 * - OK taps where it points (held, a long press: the link menu). The page also gets mouse hover
 *   under it, so menus and buttons light up as with a mouse.
 * - When it stops near a link or button, it glides onto it and a ring shows what OK will press.
 * - The menu key opens the app's menu. Back keeps its usual meaning.
 * - It hides after a while; the next arrow only brings it back where it was.
 *
 * Or, [links] on (the start; the app's menu switches): the arrows jump between the things that can be
 * pressed, found in the page by `assets/tv-links.js`, with a ring on the chosen one and no pointer. A
 * page where nothing is found gets the pointer. Up from the top of the page goes to the header bar.
 *
 * [passKeys]: the keys go to the page as they are (full-screen video: its own controls).
 */
class TvRemote(
    private val activity: Activity,
    private val page: () -> WebView,
    private val openMenu: () -> Unit,
    private val passKeys: () -> Boolean,
    /** Something of the app's own is over the page (the error screen, find in page): Android's own focus. */
    private val covered: () -> Boolean,
    /** A round button that floats over the page (the menu's, while there is no header bar). */
    private val floating: () -> View? = { null },
    /** Nothing more on the page that way ("u", "d", "l", "r"): to the floating button, when it is on that edge. */
    private val toFloating: (String) -> Boolean = { false },
    /** Reader view: up and down scroll the text, left and right go over its links. */
    private val reading: Boolean = false,
    startWithLinks: Boolean = true,
) {
    private val density = activity.resources.displayMetrics.density
    private val decor = activity.window.decorView as ViewGroup
    private val pointer = PointerView(activity)
    private var px = -1f
    private var py = -1f
    /** The pointer came onto the floating button during this press: it stops there ([step]). */
    private var cameToButton = false
    /** Arrows held now: bits [LEFT], [RIGHT], [UP], [DOWN]. */
    private var held = 0
    private var heldSince = 0L
    private var looping = false
    private var pressDown = 0L
    private var shown = false
    private var lastHover = 0L
    /** The last move's direction (-1, 0, 1 each): the glide after a stop only goes that way. */
    private var lastDx = 0
    private var lastDy = 0
    /** Where it glides to after a stop (null: not gliding). */
    private var glideTo: Pair<Float, Float>? = null

    /** The arrows jump between links instead of moving the pointer. */
    var links = startWithLinks
        set(v) {
            field = v
            hide()
        }
    /** Nothing to jump to on this page: the pointer, until the next page. */
    private var nothingHere = false
    /** A question to the page is on its way (a held arrow repeats faster than it answers). */
    private var asking = false
    /** The bar's buttons have the focus: the arrows are Android's until it is back on the page. */
    private var inBar = false
    /** What was chosen last on each page, to start there after Back. */
    private val chosen = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 30
    }
    /** Another site's frame covers the page (a full-page ad): the pointer, until it is gone. */
    private var framed = false
    private val jumping get() = reading || links && !nothingHere && !framed
    /** Something was chosen on this page already: an arrow goes on from it, also after it hid. */
    private var begun = false
    private var backHeld = false

    init {
        // Over everything: the floating menu button has an elevation of its own.
        pointer.translationZ = 100 * density
        decor.addView(pointer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        pointer.visibility = View.INVISIBLE
        // The page has the focus, not the first button of the bar (which showed a grey circle).
        decor.post { focusPage() }
    }

    /**
     * The page has the remote. Without touch, a WebView that gets the focus also focuses the page's
     * first link and scrolls to it: the page jumped to its top, and OK pressed nothing.
     */
    private fun focusPage() {
        val web = page()
        web.settings.setNeedInitialFocus(false)
        if (!web.hasFocus()) web.requestFocus()
    }

    /** True when it took the key. */
    fun onKey(e: KeyEvent): Boolean {
        if (passKeys()) { if (shown) hide(); return false }
        // Back held: the menu, from anywhere on the page (many remotes have no menu key).
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_DOWN && e.isLongPress) { backHeld = true; openMenu(); return true }
            if (e.action == KeyEvent.ACTION_UP && backHeld) { backHeld = false; return true }
            return backHeld
        }
        // From the floating button any arrow goes back to the page (it lies over it, so Android finds no way).
        val button = floating()
        if (inBar && button?.isFocused == true && e.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (e.action == KeyEvent.ACTION_DOWN) { focusPage(); inBar = false }
            return true
        }
        if (inBar && !jumping) { if (activity.currentFocus !is WebView) return false; inBar = false }
        if (jumping) onLinkKey(e)?.let { return it }
        val bit = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> UP
            KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
            else -> 0
        }
        if (bit != 0) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                stillFramed()
                val wasShown = shown
                show()
                pointer.ring = null
                glideTo = null
                if (held == 0) { heldSince = SystemClock.uptimeMillis(); cameToButton = false }
                held = held or bit
                // The first press after it was hidden only brings it back.
                if (wasShown) { step(STEP_DP * density); loop() }
                else held = 0
            } else if (e.action == KeyEvent.ACTION_UP) {
                held = held and bit.inv()
                if (held == 0) { heldSince = 0; pointer.removeCallbacks(snap); pointer.postDelayed(snap, SNAP_DELAY_MS) }
            }
            hideLater()
            return true
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (!shown) {
                    // OK while it is hidden: show it first, so nothing is pressed unseen.
                    if (e.action == KeyEvent.ACTION_UP) show()
                    hideLater()
                    return true
                }
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                    pressDown = SystemClock.uptimeMillis()
                    pointer.down = true
                    touch(MotionEvent.ACTION_DOWN)
                } else if (e.action == KeyEvent.ACTION_UP && pressDown != 0L) {
                    touch(MotionEvent.ACTION_UP)
                    pressDown = 0L
                    pointer.down = false
                    // The page may change under it (a menu opened): look again.
                    pointer.removeCallbacks(snap); pointer.postDelayed(snap, 400)
                    pointer.postDelayed(::stillFramed, 900)
                }
                hideLater()
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (e.action == KeyEvent.ACTION_UP) openMenu()
                return true
            }
        }
        return false
    }

    /** A new page: what was under the pointer is gone. */
    fun pageChanged() {
        nothingHere = false
        framed = false
        begun = false
        pointer.ring = null
        pointer.invalidate()
    }

    /** Jumping between links: true / false as [onKey]; null: not decided here. */
    private fun onLinkKey(e: KeyEvent): Boolean? {
        if (covered()) { if (shown) hide(); return false }
        if (inBar) {
            val f = activity.currentFocus
            if (f != null && f !is WebView) return if (e.keyCode == KeyEvent.KEYCODE_MENU) null else false
            inBar = false
        }
        val dir = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "l"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "r"
            KeyEvent.KEYCODE_DPAD_UP -> "u"
            KeyEvent.KEYCODE_DPAD_DOWN -> "d"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> ""
            else -> return null
        }
        if (dir.isEmpty()) {
            // Nothing is pressed unseen; else the same press as the pointer's, on the ring.
            if (shown && pointer.ring != null) return null
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) start()
            return true
        }
        if (e.action == KeyEvent.ACTION_DOWN && !asking) {
            if (reading) ask("read('$dir')") { onMoved(it, dir, fresh = e.repeatCount == 0) }
            else if (!begun) start(dir)
            else ask("move('$dir')") { onMoved(it, dir, fresh = e.repeatCount == 0) }
        }
        hideLater()
        return true
    }

    private fun onMoved(a: JSONArray?, dir: String, fresh: Boolean) {
        when (a?.optInt(0)) {
            1 -> choose(a)
            4 -> toFrame()
            // The page scrolled and the chosen thing left the screen (reading: wait for the scroll to end).
            2 -> if (reading) { pointer.removeCallbacks(follow); pointer.postDelayed(follow, 60) } else { pointer.ring = null; pointer.invalidate() }
            0 -> if (fresh && !toFloating(dir) && dir == "u") toBar()
        }
    }

    private fun toFrame() {
        framed = true
        pointer.ring = null
        show()
        hideLater()
    }

    /** The frame that covered the page was closed: back to its links. */
    private fun stillFramed() {
        if (framed && !asking) ask("framed()") { if (framed && it?.optInt(0) == 0) { framed = false; hide() } }
    }

    /** The remote to a button of the bar; false: it is there already. */
    fun goTo(button: View): Boolean {
        if (button.isFocused || !button.requestFocus()) return false
        inBar = true
        hide()
        return true
    }

    /** Up from the top of the page: the buttons of the bar above it, or the menu when there is none. */
    private fun toBar() {
        val above = page().focusSearch(View.FOCUS_UP)
        if (above != null && above !is WebView && above.requestFocus(View.FOCUS_UP)) {
            inBar = true
            hide()
        } else openMenu()
    }

    /** The ring where it was, or on the page's first thing; [dir] then counts as a press when it was only hidden. */
    private fun start(dir: String? = null) {
        focusPage()
        val last = org.json.JSONObject.quote(page().url?.let { chosen[it] }.orEmpty())
        ask("start($last,${dir?.let { "'$it'" }})") { a ->
            if (a?.optInt(0) == 1) { pointer.ringFrom = null; pointer.ring = null; choose(a) }
            else if (a?.optInt(0) == 2) begun = true
            else if (a?.optInt(0) == 4) toFrame()
            // Still loading: the next press looks again.
            else if (page().progress == 100) { nothingHere = true; show(); hideLater() }
        }
    }

    private fun choose(a: JSONArray, followed: Boolean = false) {
        val web = page()
        val k = web.width / a.getDouble(7).toFloat()
        val at = IntArray(2).also { web.getLocationInWindow(it) }
        fun x(i: Int) = a.getDouble(i).toFloat() * k + at[0]
        fun y(i: Int) = a.getDouble(i).toFloat() * k + at[1]
        begun = true
        px = x(5); py = y(6)
        if (!shown) { shown = true; pointer.bringToFront(); pointer.visibility = View.VISIBLE }
        pointer.glideRing(RectF(x(1), y(2), x(3), y(4)), jump = followed)
        a.optString(8).takeIf { it.isNotEmpty() }?.let { href -> web.url?.let { chosen[it] = href } }
        pointer.removeCallbacks(follow); pointer.postDelayed(follow, if (reading) 120 else FOLLOW_MS)
        if (!followed) hideLater()
    }

    /** The page moves under the ring (it loads, plays, opens a box): the ring follows what it is on. */
    private val follow = object : Runnable {
        override fun run() {
            if (!shown || !jumping || pointer.ring == null) return
            if (!asking && pressDown == 0L) ask("here()") { a ->
                if (a == null) { pointer.ring = null; pointer.invalidate() }
                else if (shown) choose(a, followed = true)
            } else pointer.postDelayed(this, FOLLOW_MS)
        }
    }

    private var asked = 0

    private fun ask(call: String, answer: (JSONArray?) -> Unit) {
        asking = true
        val n = ++asked
        val web = page()
        // A page that does not answer must not leave the remote dead.
        pointer.postDelayed({ if (asked == n) asking = false }, 1500)
        web.evaluateJavascript("$linksScript\n;__wrappliLinks.$call") { r ->
            if (n != asked) return@evaluateJavascript
            asking = false
            if (web !== page()) return@evaluateJavascript
            answer(runCatching { JSONArray(r) }.getOrNull())
        }
    }

    private val linksScript by lazy { activity.assets.open("tv-links.js").bufferedReader().use { it.readText() } }

    fun hide() {
        shown = false
        held = 0
        pointer.ring = null
        pointer.visibility = View.INVISIBLE
        pointer.removeCallbacks(hideNow)
    }

    private fun show() {
        if (px < 0) { px = decor.width / 2f; py = decor.height / 2f }
        shown = true
        pointer.bringToFront()
        pointer.visibility = View.VISIBLE
        pointer.alpha = 1f
        pointer.invalidate()
        hover()
    }

    private val hideNow = Runnable {
        if (held != 0 || pressDown != 0L) return@Runnable
        pointer.animate().alpha(0f).setDuration(300).withEndAction { if (held == 0) hide() }.start()
    }

    private fun hideLater() {
        pointer.removeCallbacks(hideNow)
        pointer.animate().cancel(); pointer.alpha = 1f
        pointer.postDelayed(hideNow, HIDE_AFTER_MS)
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val g = glideTo
            if (held == 0 && g == null) { looping = false; return }
            if (held != 0) {
                // Speed: from slow (aiming) to fast (travel) over RAMP_MS.
                val t = ((SystemClock.uptimeMillis() - heldSince).toFloat() / RAMP_MS).coerceIn(0f, 1f)
                step((MIN_DP + (MAX_DP - MIN_DP) * t * t) * density)
            } else if (g != null) {
                px += (g.first - px) * 0.35f; py += (g.second - py) * 0.35f
                if (kotlin.math.abs(g.first - px) < 1 && kotlin.math.abs(g.second - py) < 1) { px = g.first; py = g.second; glideTo = null }
                pointer.invalidate()
                hover()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun loop() {
        if (looping) return
        looping = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /** Moves by [d] pixels along the held arrows; against an edge, scrolls instead. */
    private fun step(d: Float) {
        val dx = (if (held and RIGHT != 0) d else 0f) - (if (held and LEFT != 0) d else 0f)
        val dy = (if (held and DOWN != 0) d else 0f) - (if (held and UP != 0) d else 0f)
        val maxX = decor.width - 1f
        val maxY = decor.height - 1f
        val nx = (px + dx).coerceIn(0f, maxX)
        val ny = (py + dy).coerceIn(0f, maxY)
        // What did not fit is scrolled: the page moves instead of the pointer.
        if (dx != 0f || dy != 0f) { lastDx = kotlin.math.sign(dx).toInt(); lastDy = kotlin.math.sign(dy).toInt() }
        val sx = (px + dx) - nx
        val sy = (py + dy) - ny
        // Brought to the floating button at the edge: it stays there to be pressed. Scrolling on would
        // slide the button away from under it. Another press of the arrow does scroll.
        if ((nx != px || ny != py) && floating()?.let(::isUnder) != true) {
            px = nx; py = ny
            if (floating()?.let(::isUnder) == true) cameToButton = true
        } else { px = nx; py = ny }
        if ((sx != 0f || sy != 0f) && !(cameToButton && floating()?.let(::isUnder) == true)) scroll(sx, sy)
        pointer.invalidate()
        hover()
    }

    private val pointerProps = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })

    private fun mouse(action: Int, h: Float = 0f, v: Float = 0f, atX: Float = px, atY: Float = py): MotionEvent {
        val c = MotionEvent.PointerCoords().apply {
            x = atX; y = atY
            setAxisValue(MotionEvent.AXIS_HSCROLL, h); setAxisValue(MotionEvent.AXIS_VSCROLL, v)
        }
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(now, now, action, 1, pointerProps, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
    }

    /** Scrolls what is under the pointer by about [dx], [dy] pixels (positive: further down / right). */
    private fun scroll(dx: Float, dy: Float) {
        val vc = ViewConfiguration.get(activity)
        // A wheel step is this many pixels; down the page is a negative wheel value.
        // At the top of the screen the pointer is on the header bar, which does not scroll (scrolling
        // up did nothing): the event goes to the page's nearest point.
        val web = page()
        val at = IntArray(2).also { web.getLocationInWindow(it) }
        val e = mouse(
            MotionEvent.ACTION_SCROLL, h = dx / vc.scaledHorizontalScrollFactor, v = -dy / vc.scaledVerticalScrollFactor,
            atX = px.coerceIn(at[0] + 1f, maxOf(at[0] + 1f, at[0] + web.width - 2f)),
            atY = py.coerceIn(at[1] + 1f, maxOf(at[1] + 1f, at[1] + web.height - 2f)),
        )
        decor.dispatchGenericMotionEvent(e)
        e.recycle()
    }

    private fun hover() {
        val now = SystemClock.uptimeMillis()
        if (now - lastHover < 32) return
        lastHover = now
        val e = mouse(MotionEvent.ACTION_HOVER_MOVE)
        decor.dispatchGenericMotionEvent(e)
        e.recycle()
    }

    private fun touch(action: Int) {
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(pressDown, now, action, px, py, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        decor.dispatchTouchEvent(e)
        e.recycle()
    }

    /** After a stop: the nearest link or button within reach, glided onto, with a ring around it. */
    private val snap = Runnable {
        val web = page()
        if (!shown || held != 0 || !web.isShown) return@Runnable
        if (jumping) { if (!asking) ask("here()") { a -> if (a != null) choose(a) else { pointer.ring = null; pointer.invalidate() } }; return@Runnable }
        val at = IntArray(2).also { web.getLocationInWindow(it) }
        val wx = px - at[0]
        val wy = py - at[1]
        // On the floating button: OK presses that, not a link of the page behind it.
        if (floating()?.let(::isUnder) == true) { pointer.ring = null; pointer.invalidate(); return@Runnable }
        if (wx < 0 || wy < 0 || wx > web.width || wy > web.height) return@Runnable
        val js = "(function(w,x,y){var s=innerWidth/w;x*=s;y*=s;var r=${REACH_DP * density}*s;" + SNAP_JS + "})(${web.width},$wx,$wy)"
        web.evaluateJavascript(js) { result ->
            if (!shown || held != 0) return@evaluateJavascript
            val n = result?.trim('"', '[', ']')?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }
            if (n == null || n.size != 6) { pointer.ring = null; pointer.invalidate(); return@evaluateJavascript }
            val k = web.width / n[4]
            val ring = RectF(n[0] * k + at[0], n[1] * k + at[1], n[2] * k + at[0], n[3] * k + at[1])
            // Big things (a whole card or the page) get no ring and no glide: the site's own hover shows.
            if (ring.width() > web.width * 0.6f || ring.height() > web.height * 0.5f) { pointer.ring = null; pointer.invalidate(); return@evaluateJavascript }
            pointer.ring = ring
            if (!ring.contains(px, py)) {
                val inset = minOf(ring.width(), ring.height()) / 4
                val gx = px.coerceIn(ring.left + inset, ring.right - inset)
                val gy = py.coerceIn(ring.top + inset, ring.bottom - inset)
                // Only onward: pulled back onto the link it just left, the pointer could never leave it.
                if ((gx - px) * lastDx + (gy - py) * lastDy < 0) { pointer.ring = null; pointer.invalidate(); return@evaluateJavascript }
                glideTo = gx to gy
                loop()
            }
            pointer.invalidate()
        }
    }

    private fun isUnder(v: View): Boolean {
        if (!v.isShown || v.alpha < 0.5f) return false
        val at = IntArray(2).also { v.getLocationInWindow(it) }
        return px >= at[0] && px <= at[0] + v.width && py >= at[1] && py <= at[1] + v.height
    }

    private inner class PointerView(context: Context) : View(context) {
        var ring: RectF? = null
        /** The ring on its way between two links: where it left from, and how far along (0..1). */
        var ringFrom: RectF? = null
        private var ringAt = 1f
        private var ringMove: ValueAnimator? = null

        /** Moves the ring to [to], gliding from where it is drawn now. */
        fun glideRing(to: RectF, jump: Boolean) {
            if (ring == to) return
            val from = ring?.takeIf { !jump }?.let { drawnRing(it) }
            ringMove?.cancel()
            ring = to
            ringFrom = from
            ringAt = if (from == null) 1f else 0f
            invalidate()
            if (from != null) ringMove = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 160
                interpolator = DecelerateInterpolator(2f)
                addUpdateListener { ringAt = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        private fun drawnRing(to: RectF): RectF {
            val f = ringFrom ?: return to
            fun mid(a: Float, b: Float) = a + (b - a) * ringAt
            return RectF(mid(f.left, to.left), mid(f.top, to.top), mid(f.right, to.right), mid(f.bottom, to.bottom))
        }
        var down = false
            set(v) { field = v; invalidate() }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xf2ffffff.toInt() }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2 * density; color = 0xb3000000.toInt()
        }
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 }
        private val ringIn = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3.5f * density; color = 0xff2f7df6.toInt()
        }
        private val ringOut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 7 * density; color = 0xe6ffffff.toInt()
        }

        init {
            isClickable = false; isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            ring?.let { to ->
                val r = if (jumping) drawnRing(to) else to
                val p = (if (down) 1 else 4) * density
                val rr = RectF(r.left - p, r.top - p, r.right + p, r.bottom + p)
                canvas.drawRoundRect(rr, 10 * density, 10 * density, ringOut)
                canvas.drawRoundRect(rr, 10 * density, 10 * density, ringIn)
            }
            if (jumping) return
            // On a link it gets smaller and see-through, so the link's text stays readable.
            val onLink = ring != null
            val r = (if (down) 7 else if (onLink) 8 else 11) * density
            canvas.drawCircle(px, py + density, r + 2 * density, shadow)
            fill.alpha = if (onLink) 0x80 else 0xf2
            canvas.drawCircle(px, py, r, fill)
            canvas.drawCircle(px, py, r, edge)
        }

        override fun onTouchEvent(event: MotionEvent?) = false
    }

    companion object {
        private const val LEFT = 1
        private const val RIGHT = 2
        private const val UP = 4
        private const val DOWN = 8
        /** One short press. */
        private const val STEP_DP = 8f
        private const val MIN_DP = 3f
        private const val MAX_DP = 14f
        private const val RAMP_MS = 900f
        private const val SNAP_DELAY_MS = 150L
        private const val HIDE_AFTER_MS = 8000L
        private const val FOLLOW_MS = 600L
        /** How far from the pointer a link still counts as "here", in dp. */
        private const val REACH_DP = 28

        /** On a TV: a clear ring on a bar's button while the remote is on it (Android's own shade is hardly seen). */
        fun markFocus(v: View, color: Int) {
            if (!isTv(v.context)) return
            val density = v.resources.displayMetrics.density
            v.foreground = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color and 0x00ffffff or 0x33000000)
                    setStroke((3 * density).toInt(), color)
                })
            }
        }

        /** A TV (Android TV, Google TV): no touchscreen, a remote. */
        // Not UiModeManager: asked in attachBaseContext, it crashes on Android 17 (it looks for the display
        // of a screen that has no context yet).
        fun isTv(context: Context): Boolean =
            context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION ||
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

        /**
         * In the page, with x, y, r in CSS pixels: the nearest clickable thing to (x, y) within r,
         * as [left, top, right, bottom, innerWidth, inside], or null.
         */
        private val SNAP_JS = """
            var sel='a[href],button,input:not([type=hidden]),select,textarea,summary,label[for],[role=button],[role=link],[role=tab],[role=menuitem],[role=checkbox],[role=switch],[role=option],[onclick],[tabindex]:not([tabindex="-1"])';
            var best=null,bd=1e9,d=r*0.7;
            var pts=[[0,0],[r,0],[-r,0],[0,r],[0,-r],[d,d],[-d,d],[d,-d],[-d,-d],[r/2,0],[-r/2,0],[0,r/2],[0,-r/2]];
            for(var i=0;i<pts.length;i++){
              var e=document.elementFromPoint(x+pts[i][0],y+pts[i][1]);
              var c=e&&e.closest&&e.closest(sel);
              if(!c)continue;
              var b=c.getBoundingClientRect();
              if(b.width<2||b.height<2)continue;
              var dx=Math.max(b.left-x,0,x-b.right),dy=Math.max(b.top-y,0,y-b.bottom),dd=dx*dx+dy*dy;
              if(dd<bd){bd=dd;best=b;}
              if(dd==0)break;
            }
            return best?[best.left,best.top,best.right,best.bottom,innerWidth,bd==0?1:0]:null;
        """.trimIndent().replace("\n", "")
    }
}
