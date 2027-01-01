package net.wzmn.wrappli.shell

import android.app.ActivityManager
import android.content.Context
import android.os.SharedMemory
import android.system.OsConstants
import android.util.Base64
import android.util.Log
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import net.wzmn.wrappli.webmanifest.Argon2id
import org.json.JSONObject

/**
 * Ente makes the key from the password in up to a gigabyte of memory at once. A phone's browser engine often gives a page less,
 * and Ente then says that the browser is "not powerful enough". Only then the same is worked out here, in the app's own process:
 * for Ente's own pages alone ([EnteAuth]), with nothing kept or written down.
 */
internal object SlowKey {
    const val NAME = "wrappliSlowKey"
    private const val PIECE = 64 * 1024 * 1024
    private const val MOST = 1L shl 30
    private val busy = AtomicBoolean()

    fun install(w: WebView, origins: Set<String>) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        val app = w.context.applicationContext
        runCatching {
            WebViewCompat.addWebMessageListener(w, NAME, origins) { _, message, _, isMainFrame, proxy ->
                if (!isMainFrame) return@addWebMessageListener
                val m = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull() ?: return@addWebMessageListener
                fun say(key: String?) = w.post { runCatching { proxy.postMessage(JSONObject().put("n", m.optInt("n")).put("key", key ?: JSONObject.NULL).toString()) } }
                if (!busy.compareAndSet(false, true)) { say(null); return@addWebMessageListener }
                Thread({
                    val key = try {
                        work(app, m)
                    } catch (e: Throwable) {
                        // (an OutOfMemoryError too: the page then says what it would have said)
                        Log.w("Wrappli", "key from the password: ${e.javaClass.simpleName}"); null
                    } finally { busy.set(false) }
                    say(key)
                }, "wrappli-key").start()
            }
        }.onFailure { Log.w("Wrappli", "key from the password: $it") }
    }

    private fun work(ctx: Context, m: JSONObject): String? {
        val memory = m.getLong("memory"); val passes = m.getInt("passes")
        if (memory !in 8192..MOST || passes !in 1..64) return null
        val info = ActivityManager.MemoryInfo().also { (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }
        // More than three quarters of all there is: Android would end the app in the middle of it.
        if (memory > info.totalMem / 4 * 3) { Log.w("Wrappli", "key from the password: this phone has too little memory"); return null }
        val perPiece = PIECE / 1024
        val n = Argon2id.blocks(memory)
        val held = ArrayList<SharedMemory>(); val seen = ArrayList<ByteBuffer>()
        val password = m.getString("password").toByteArray()
        val begun = System.currentTimeMillis()
        try {
            repeat((n + perPiece - 1) / perPiece) {
                val s = SharedMemory.create("key", PIECE); held += s
                seen += s.map(OsConstants.PROT_READ or OsConstants.PROT_WRITE, 0, PIECE).order(ByteOrder.nativeOrder())
            }
            val room = Argon2id.Pieces(seen.map { it.asLongBuffer() }, perPiece)
            val key = Argon2id.hash(password, Base64.decode(m.getString("salt"), Base64.DEFAULT), passes, memory, 32, room) ?: return null
            Log.i("Wrappli", "key from the password: ${memory shr 20} MB, $passes passes, ${System.currentTimeMillis() - begun} ms")
            return Base64.encodeToString(key, Base64.NO_WRAP).also { key.fill(0) }
        } finally {
            password.fill(0)
            seen.forEach { runCatching { SharedMemory.unmap(it) } }
            held.forEach { runCatching { it.close() } }
        }
    }
}
