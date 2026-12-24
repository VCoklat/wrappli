package net.wzmn.wrappli.shell

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import android.annotation.SuppressLint
import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver

/**
 * The parts of androidx.webkit that the Android 5 template's older copy does not have (scripts in a
 * world of their own, what extensions run on). `src/legacy` has the same object, doing nothing.
 * The callers check [worlds] before the rest ([Extensions.supported]).
 */
@SuppressLint("RequiresFeature")
internal object NewerWebKit {
    val worlds get() = WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)

    fun world(w: WebView, name: String): Any = WebViewCompat.getExecutionWorld(w, name)

    fun listen(w: WebView, name: String, origins: Set<String>, world: Any, listener: (WebView, WebMessageCompat, Uri, Boolean, JavaScriptReplyProxy) -> Unit) =
        WebViewCompat.addWebMessageListener(w, name, origins, world as androidx.webkit.JavaScriptExecutionWorld, WebViewCompat.WebMessageListener(listener))

    /** [js] in [world] of every page from the next one on: as it starts, or once it is read. */
    fun inject(w: WebView, js: String, atStart: Boolean, origins: Set<String>, world: Any): ScriptHandler = WebViewCompat.addJavaScriptOnEvent(
        w, js, if (atStart) WebViewCompat.INJECTION_EVENT_DOCUMENT_START else WebViewCompat.INJECTION_EVENT_DOCUMENT_END, origins, world as androidx.webkit.JavaScriptExecutionWorld,
    )

    fun execute(reply: JavaScriptReplyProxy, js: String, failed: (Any) -> Unit, done: (String?) -> Unit = {}) =
        reply.executeJavaScript(js, object : WebViewOutcomeReceiver<String, JavaScriptExecutionException> {
            override fun onResult(result: String?) = done(result)
            override fun onError(error: JavaScriptExecutionException) = failed(error)
        })
}
