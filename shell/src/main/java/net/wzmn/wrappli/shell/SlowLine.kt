package net.wzmn.wrappli.shell

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import net.wzmn.wrappli.webmanifest.LineMeter

/**
 * On a slow line (about 1.6 Mbit/s or less, also behind Wi-Fi or a VPN) pages come without the site's own fonts,
 * whose text stays unseen until they are there, and videos as on mobile data. Part of "Data and battery saver".
 *
 * Measured while a page loads ([LineMeter]), and kept for the next start on the same kind of network.
 */
object SlowLine {
    private const val VALID_MS = 12 * 60 * 60 * 1000L
    private const val LONGEST_MS = 20_000L

    /** Many pages go on loading after they say that they have. */
    private const val AFTER_MS = 4_000L
    private const val AGAIN_MS = 60_000L
    private const val AGAIN_FOR_MS = 8_000L
    private val main = Handler(Looper.getMainLooper())
    private var measuring: Runnable? = null
    private var until = 0L
    private var begun = 0L

    @Volatile var slow = false
        private set

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wrappli", Context.MODE_PRIVATE)

    private fun kind(ctx: Context): String {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let(cm::getNetworkCapabilities) ?: return "none"
        val on = listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_CELLULAR, NetworkCapabilities.TRANSPORT_ETHERNET, NetworkCapabilities.TRANSPORT_VPN)
        return on.filter(caps::hasTransport).joinToString(",")
    }

    /** What was found last, if that was not long ago and on the same kind of network. */
    fun recall(ctx: Context) {
        val (kind, time) = prefs(ctx).getString("slowLine", null)?.split('|')?.takeIf { it.size == 2 } ?: return
        slow = kind == kind(ctx) && System.currentTimeMillis() - (time.toLongOrNull() ?: 0) in 0..VALID_MS
    }

    /** A page begins to load. [changed]: the line turned out slow, or no longer so. */
    fun measure(ctx: Context, changed: () -> Unit) {
        stop()
        val meter = LineMeter(slow)
        begun = SystemClock.uptimeMillis()
        until = SystemClock.uptimeMillis() + LONGEST_MS
        val uid = Process.myUid()
        val look = object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val bytes = TrafficStats.getUidRxBytes(uid)
                if (bytes < 0) return stop()
                meter.add(now, bytes)
                val found = meter.slow
                if (found != null && found != slow) {
                    slow = found
                    if (found) prefs(ctx).edit().putString("slowLine", kind(ctx) + "|" + System.currentTimeMillis()).apply()
                    else prefs(ctx).edit().remove("slowLine").apply()
                    changed()
                }
                if (found == false || now > until) stop() else main.postDelayed(this, LineMeter.EVERY_MS)
            }
        }
        measuring = look
        look.run()
    }

    /**
     * The page goes on to another address without loading anew, as most apps do all day: the line may be another one by now.
     * Looked at again now and then, not at each step.
     */
    fun again(ctx: Context, changed: () -> Unit) {
        if (measuring != null || SystemClock.uptimeMillis() - begun < AGAIN_MS) return
        measure(ctx, changed)
        until = begun + AGAIN_FOR_MS
    }

    /** The page says that it has loaded. */
    fun loaded() {
        until = minOf(until, SystemClock.uptimeMillis() + AFTER_MS)
    }

    fun stop() {
        measuring?.let(main::removeCallbacks)
        measuring = null
    }
}
