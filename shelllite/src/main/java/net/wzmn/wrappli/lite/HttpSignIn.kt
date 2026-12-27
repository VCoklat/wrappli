package net.wzmn.wrappli.lite

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.os.SystemClock
import android.text.InputType
import android.webkit.HttpAuthHandler
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * The question a site asks through the browser itself (HTTP Basic or Digest sign-in: gomuks web, routers, home servers).
 * A WebView does not ask it on its own: it refuses quietly, and such a site can never be signed in to.
 * What is typed is given to the site and not kept by the app; the engine remembers it until the app closes.
 */
class HttpSignIn(private val activity: Activity) {
    private class Asking(val dialog: AlertDialog, val handlers: MutableList<HttpAuthHandler>)
    private val open = HashMap<String, Asking>()
    /** When a name and password were last given, by site: asked again soon after, they were wrong. */
    private val given = HashMap<String, Long>()

    /**
     * @param hosts the page shown and the one being opened. A part of the page from another site gets no question (as in
     * Chrome): it could pass for this site's own.
     */
    fun ask(view: WebView, handler: HttpAuthHandler, host: String?, realm: String?, hosts: List<String?>) {
        val known = hosts.filterNotNull()
        if (host == null || activity.isFinishing || activity.isDestroyed || (known.isNotEmpty() && known.none { it.equals(host, ignoreCase = true) })) {
            handler.cancel()
            return
        }
        // Several files of a page ask at once: one question for all.
        val key = "$host $realm"
        open[key]?.let { it.handlers += handler; return }
        val density = activity.resources.displayMetrics.density
        val pad = (24 * density).toInt()
        val page = view.url?.let(Uri::parse)
        val message = buildString {
            append(host)
            if (page?.scheme == "http" && page.host.equals(host, ignoreCase = true)) append("\n\n").append(activity.getString(R.string.auth_plain))
            // Not the first try: what was typed before was refused (old WebViews do not say so themselves).
            if (!handler.useHttpAuthUsernamePassword() || given[key]?.let { SystemClock.elapsedRealtime() - it < AGAIN_MS } == true) append("\n\n").append(activity.getString(R.string.auth_wrong))
        }
        fun field(hint: Int, type: Int) = EditText(activity).apply { setHint(hint); inputType = InputType.TYPE_CLASS_TEXT or type; setSingleLine() }
        val user = field(R.string.auth_user, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val password = field(R.string.auth_password, InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
            transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 0, pad, 0)
            addView(user); addView(password)
        }
        val handlers = mutableListOf(handler)
        var answered = false
        val dialog = AlertDialog.Builder(activity).setTitle(R.string.auth_sign_in).setMessage(message)
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton(R.string.auth_sign_in) { _, _ ->
                answered = true
                open.remove(key)
                given[key] = SystemClock.elapsedRealtime()
                handlers.forEach { it.proceed(user.text.toString(), password.text.toString()) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { if (!answered) { open.remove(key); handlers.forEach { it.cancel() } } }
            .create()
        // Not closed by a tap beside it, with half a password typed.
        dialog.setCanceledOnTouchOutside(false)
        open[key] = Asking(dialog, handlers)
        dialog.show()
        user.requestFocus()
    }

    /** The screen closes: so do its questions. */
    fun close() = open.values.toList().forEach { it.dialog.dismiss() }

    private companion object { const val AGAIN_MS = 30_000L }
}
