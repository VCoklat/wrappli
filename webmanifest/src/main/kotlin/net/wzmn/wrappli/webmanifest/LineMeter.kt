package net.wzmn.wrappli.webmanifest

/**
 * Tells a slow line by what an app receives while a page loads: Android knows only the phone's own part of the
 * way, not a slow connection behind the Wi-Fi or a VPN through a relay.
 *
 * A slow line gives about the same, and little, every half second for a while. A slow site gives now and then;
 * that says nothing.
 */
class LineMeter {
    companion object {
        const val EVERY_MS = 500L

        /** Bytes a second: up to 1.6 Mbit/s a line is slow, from 2.4 it is not. */
        const val SLOW = 200_000
        const val FAST = 300_000
        private const val STEADY = 4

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
        if (rates.size > STEADY) rates.removeFirst()
        val most = rates.max()
        if (most >= FAST) slow = false
        else if (rates.size == STEADY && most < SLOW && most >= SLOW / 40 && rates.min() >= most * 0.6) slow = true
    }
}
