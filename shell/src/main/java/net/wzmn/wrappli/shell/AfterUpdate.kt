package net.wzmn.wrappli.shell

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * The page and its history over an update started from inside the app: Android closes the app while
 * it is replaced and keeps nothing of its screen. The engine's own state of the page (the addresses
 * to go back to, the place on the page, what was typed) is written just before, and read once when
 * the new version opens.
 *
 * It is as private as the cookies: kept only in this app's own folder, never in a backup and never
 * handed to Wrappli. Gone once read, once the app is back in front without an update, or after an hour.
 */
object AfterUpdate {
    private const val FORMAT = 1
    private const val MAX_BYTES = 8_000_000
    private const val MAX_AGE_MS = 60 * 60_000L

    private fun file(ctx: Context) = File(ctx.noBackupFilesDir, "after-update")

    /** On the main thread. [url]: the address the app will be asked to open afterwards. @return writes it; run it off the main thread. */
    fun keep(web: WebView, url: String?): () -> Unit {
        val ctx = web.context.applicationContext
        val state = Bundle()
        if (web.saveState(state) == null) return {}
        @Suppress("DEPRECATION")
        val parts = state.keySet().mapNotNull { k -> (state.get(k) as? ByteArray)?.let { k to it } }
        return {
            val f = file(ctx)
            val part = File(f.path + ".part")
            runCatching {
                if (parts.isEmpty() || parts.sumOf { it.second.size } > MAX_BYTES) { f.delete(); return@runCatching }
                DataOutputStream(part.outputStream().buffered()).use { o ->
                    o.writeInt(FORMAT)
                    o.writeLong(System.currentTimeMillis())
                    o.writeUTF(url.orEmpty().takeIf { it.length < 8192 }.orEmpty())
                    o.writeInt(parts.size)
                    for ((k, v) in parts) { o.writeUTF(k); o.writeInt(v.size); o.write(v) }
                }
                if (!part.renameTo(f)) f.delete()
            }.onFailure { f.delete() }
            part.delete()
        }
    }

    /** The app is in front and nothing was updated: what was kept is of no use. */
    fun forget(ctx: Context) { file(ctx).delete() }

    /** Puts the page back, if the app was just updated and [intent] asks for nothing else. @return false: open as usual. */
    fun restore(web: WebView, intent: Intent?): Boolean {
        val ctx = web.context.applicationContext
        val f = file(ctx)
        if (!f.exists()) return false
        val state = runCatching {
            DataInputStream(f.inputStream().buffered()).use { i ->
                if (i.readInt() != FORMAT) return@runCatching null
                val at = i.readLong()
                val url = i.readUTF()
                val updated = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
                if (updated < at || System.currentTimeMillis() - at !in 0..MAX_AGE_MS) return@runCatching null
                val asked = intent?.action == Intent.ACTION_MAIN || (intent?.action == Intent.ACTION_VIEW && url.isNotEmpty() && intent.dataString == url)
                if (!asked) return@runCatching null
                Bundle().apply {
                    repeat(i.readInt()) {
                        val k = i.readUTF()
                        val size = i.readInt()
                        require(size in 0..MAX_BYTES)
                        putByteArray(k, ByteArray(size).also(i::readFully))
                    }
                }
            }
        }.getOrNull()
        // First: if the engine cannot take it, the next start is an ordinary one.
        f.delete()
        val list = state?.let { runCatching { web.restoreState(it) }.getOrNull() }
        Log.i("Wrappli", "after update: ${list?.size ?: 0} pages back")
        return (list?.size ?: 0) > 0
    }
}
