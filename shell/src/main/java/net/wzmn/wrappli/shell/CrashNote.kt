package net.wzmn.wrappli.shell

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Process
import android.util.Log
import android.webkit.WebView
import kotlin.concurrent.thread

/**
 * The app was closed while it was being used: the next time it opens, a quiet notification offers a note of why, for
 * the user to share with whom they like. Nothing is sent by itself. Android lets an app read its own log lines, also
 * those of its last run: a Java error and a crash of the engine are in them. When neither is there, Android closed the
 * app (as when memory runs out), and that is told too.
 */
internal object CrashNote {
    private const val KEY = "in_front_pid"
    private const val CHANNEL = "closed"
    private const val ID = 0x57c1
    private var looked = false
    /** One after the other: "in use" is never written after "left". */
    private val disk by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "wrappli-in-use").apply { isDaemon = true } } }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wrappli_closed", Context.MODE_PRIVATE)

    /** Call from `onStart`. */
    fun shown(ctx: Activity, private: Boolean) {
        val p = prefs(ctx)
        if (!looked) {
            looked = true
            val pid = p.getInt(KEY, 0)
            // In this same process the screen was only made again.
            if (pid != 0 && pid != Process.myPid() && !private) thread(name = "closed") { runCatching { offer(ctx, pid) } }
        }
        // Written at once, what comes next may be the end; and not while the first picture waits for the disk.
        disk.execute { p.edit().putInt(KEY, Process.myPid()).commit() }
    }

    /** Call from `onStop`: closed from here on, it was not in use. */
    fun hidden(ctx: Context) { val p = prefs(ctx); disk.execute { p.edit().putInt(KEY, 0).commit() } }

    private fun offer(screen: Activity, pid: Int) {
        val ctx: Context = screen.applicationContext
        val lines = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-b", "main,system,crash", "-t", "3000").redirectErrorStream(true).start()
            .inputStream.bufferedReader().use { it.readLines() }
        val text = note(ctx, pid, lines)
        val id = indonesian(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, if (id) "Aplikasi tertutup sendiri" else "App closed by itself", NotificationManager.IMPORTANCE_LOW))
        val share = Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "VH Wrappli: ${ctx.packageName}").putExtra(Intent.EXTRA_TEXT, text),
            null,
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Android 13 and later show no notification that was never allowed: then it is asked on the screen, once.
        if (!nm.areNotificationsEnabled() || nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) {
            screen.runOnUiThread {
                if (screen.isFinishing || screen.isDestroyed) return@runOnUiThread
                AlertDialog.Builder(screen)
                    .setMessage(if (id) "Aplikasi tadi tertutup sendiri. Bagikan catatan penyebabnya?" else "The app closed by itself. Share a note of why?")
                    .setPositiveButton(if (id) "Bagikan" else "Share") { _, _ -> runCatching { screen.startActivity(share) } }
                    .setNegativeButton(if (id) "Tutup" else "Close", null)
                    .show()
                Log.i("Wrappli", "the app was closed while in use: a note is offered on the screen")
            }
            return
        }
        nm.notify(
            ID,
            Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(Icon.createWithResource(ctx, R.drawable.ic_notification))
                .setContentTitle(if (id) "Aplikasi tadi tertutup sendiri" else "The app closed by itself")
                .setContentText(if (id) "Ketuk untuk membagikan catatan penyebabnya" else "Tap to share a note of why")
                .setContentIntent(PendingIntent.getActivity(ctx, ID, share, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true)
                .build(),
        )
        Log.i("Wrappli", "the app was closed while in use: a note is offered as a notification")
    }

    private fun note(ctx: Context, pid: Int, lines: List<String>): String {
        val of = Regex("^\\S+ \\S+\\s+$pid\\s")
        val error = Regex("FATAL EXCEPTION|AndroidRuntime|Fatal signal|\\bDEBUG\\b|libc\\s*:|chromium|aw_browser_terminator|OutOfMemory")
        val crash = lines.filter { error.containsMatchIn(it) && (of.containsMatchIn(it) || " DEBUG " in it || "crash_dump" in it) }
        val died = crash.any { "FATAL EXCEPTION" in it || "Fatal signal" in it }
        val m = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val engine = runCatching { WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } }.getOrNull()
        val app = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return buildString {
            appendLine("App: ${ctx.packageName} ${app.versionName} (${app.longVersionCode})")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.SUPPORTED_ABIS.firstOrNull()}, ${if (Process.is64Bit()) 64 else 32} bit")
            appendLine("Engine: $engine")
            appendLine("Memory: ${m.totalMem shr 20} MB, now free ${m.availMem shr 20} MB")
            appendLine(if (died) "Cause: a crash, below" else "Cause: no crash in the log, so Android closed it (memory?)")
            appendLine("--- crash")
            crash.takeLast(120).forEach { appendLine(clean(it)) }
            appendLine("--- last lines")
            lines.filter { of.containsMatchIn(it) }.takeLast(60).forEach { appendLine(clean(it)) }
        }.take(60_000)
    }

    /** Of an address only the site stays, and no mail address: the note may go to others. */
    private fun clean(line: String) = line
        .replace(Regex("(https?://[^/\\s\"')]+)[^\\s\"')]*"), "$1/…")
        .replace(Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+"), "…@…")
        .take(400)

    private fun indonesian(ctx: Context) = ctx.resources.configuration.locales[0].language.let { it == "in" || it == "id" }
}
