package net.wzmn.wrappli.shell

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat

/** The Android 5 template has no extensions: its copy of androidx.webkit lacks what they run on. */
@Suppress("UNUSED_PARAMETER")
internal object NewerWebKit {
    val worlds get() = false
    fun world(w: WebView, name: String): Any = name
    fun listen(w: WebView, name: String, origins: Set<String>, world: Any, listener: (WebView, WebMessageCompat, Uri, Boolean, JavaScriptReplyProxy) -> Unit) = Unit
    fun inject(w: WebView, js: String, atStart: Boolean, origins: Set<String>, world: Any): ScriptHandler = error("no extensions on Android 5")
    fun execute(reply: JavaScriptReplyProxy, js: String, failed: (Any) -> Unit, done: (String?) -> Unit = {}) = Unit
}
