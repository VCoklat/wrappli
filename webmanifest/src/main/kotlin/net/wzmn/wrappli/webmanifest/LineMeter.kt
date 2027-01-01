package net.wzmn.wrappli.webmanifest

/**
 * Tells a slow line by what an app receives while a page loads: Android knows only the phone's own part of the
 * way, not a slow connection behind the Wi-Fi or a VPN through a relay.
 *
 * A slow line gives about the same, and little, every half second for a while. A slow site gives now and then;
 * that says nothing.
 *
 * [wasSlow]: the line was slow a moment ago. One quick half second then is not enough to call it fast, unless very quick.
 */
class LineMeter(private val wasSlow: Boolean = false) {
    companion object {
        const val EVERY_MS = 500L

        /** Bytes a second: up to 1.6 Mbit/s a line is slow, from 2.4 it is not. */
        const val SLOW = 200_000
        const val FAST = 300_000
        private const val STEADY = 4

        /** A line that goes up and down (mobile data, a relay) is told by twice as long a look. */
        private const val LONG = 8

        /** Newer Androids give the same number for up to a second. */
        private const val SAME_MS = 1_200L
    }

    private var last: Pair<Long, Long>? = null
    private val rates = ArrayDeque<Double>()

    /** Null as long as there is too little to tell by. */
    var slow: Boolean? = null
        private set

    /** [bytes] have been received by [nowMs], ever. */
    fun add(nowMs: Long, bytes: Long) {
        val before = last ?: (nowMs to bytes).also { last = it }
        if (slow == false || nowMs <= before.first || bytes == before.second && nowMs - before.first < SAME_MS) return
        last = nowMs to bytes
        rates.addLast((bytes - before.second) * 1000.0 / (nowMs - before.first))
        if (rates.size > LONG) rates.removeFirst()
        val quick = rates.takeLast(STEADY).filter { it >= FAST }
        if (quick.size > 1 || quick.any { !wasSlow || it >= FAST * 2 }) { slow = false; return }
        fun slowly(n: Int, least: Double): Boolean {
            if (rates.size < n) return false
            val l = rates.takeLast(n)
            val most = l.max()
            return most < SLOW && most >= SLOW / 40 && l.min() >= most * least
        }
        // Up and down, but never a pause as a slow site makes them, and never more than a slow line gives.
        if (slowly(STEADY, 0.6) || slowly(LONG, 0.25) && rates.average() >= rates.max() * 0.45) slow = true
    }
}
