package net.wzmn.wrappli.shell

import android.app.Activity
import android.app.AlertDialog
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.wzmn.wrappli.webmanifest.SecretsFile
import org.json.JSONObject

/**
 * The app's own password keeper (Settings → Passwords and passkeys): offers to save what was typed in a
 * sign-in form, and to fill it on the very same address (scheme, host and port, as the WebView reports it,
 * never as the page says). Kept in [Secrets]: saving and filling each take one unlock.
 *
 * The page's script tells what forms the page has and what was typed when one was sent; a password is given to a
 * page only after a tap on the bar and the unlock, and only to the page that had the form. Whether the
 * site took the password shows in what follows: no password field for a moment. Main page only.
 */
object Passwords {
    private class Page(val activity: Activity, val doc: String, val origin: String, val password: Boolean, val fill: Boolean, val reply: JavaScriptReplyProxy)
    private class Typed(val origin: String, val user: String, val password: String, val at: Long)

    private const val KEEP_MS = 120_000L
    private const val SETTLED_MS = 2_000L

    private val main = Handler(Looper.getMainLooper())
    private var typed: Typed? = null
    /** Sites that ask for the name on one page and the password on the next. */
    private var name: Typed? = null
    private var page: Page? = null
    private var bar: SecretsBar? = null
    /** Pages whose offer to fill was closed. */
    private var closedFor = ""
    private val decide = Runnable { offerToSave() }

    fun install(w: WebView, activity: Activity, config: ShellConfig) {
        if (!config.passwords || !Secrets.available(activity)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching {
            WebViewCompat.addWebMessageListener(w, "wrappliPasswords", setOf("*")) { _, message, source, isMainFrame, proxy ->
                val origin = source.toString()
                val m = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull()
                if (m != null && isMainFrame && SecretsFile.isOrigin(origin)) heard(activity, origin, m, proxy, config.incognito)
            }
            WebViewCompat.addDocumentStartJavaScript(w, SCRIPT, setOf("*"))
        }.onFailure { Log.w(Secrets.TAG, "passwords: $it") }
    }

    private fun heard(a: Activity, origin: String, m: JSONObject, proxy: JavaScriptReplyProxy, incognito: Boolean) {
        val now = SystemClock.elapsedRealtime()
        when (m.optString("k")) {
            "user" -> name = Typed(origin, m.optString("user").take(200), "", now)
            "given" -> if (!incognito) {
                val user = m.optString("user").ifEmpty { name?.takeIf { it.origin == origin && now - it.at < 5 * KEEP_MS }?.user.orEmpty() }
                typed = m.optString("password").takeIf { it.isNotEmpty() && it.length <= 1000 }?.let { Typed(origin, user.take(200), it, now) }
            }
            "form" -> {
                val p = Page(a, m.optString("d"), origin, m.optBoolean("p"), m.optBoolean("fill"), proxy)
                page = p
                main.removeCallbacks(decide)
                // The form went: signed in, or only redrawn (a wrong password): seen in a moment.
                if (!p.password && typed != null) main.postDelayed(decide, SETTLED_MS)
                offerToFill(p)
            }
        }
    }

    // ---- Saving ----

    private fun offerToSave() {
        val t = typed ?: return
        val a = page?.activity ?: return
        typed = null
        if (SystemClock.elapsedRealtime() - t.at > KEEP_MS || a.isFinishing || a.isDestroyed || AppLock.isCovered(a) || t.origin in Secrets.never(a)) return
        val have = Secrets.passwords(a).firstOrNull { it.origin == t.origin && it.user == t.user }
        // The very one kept (or just filled by us).
        if (have != null && have.same.isNotEmpty() && have.same == Secrets.sameMark(t.origin, t.user, t.password)) return
        val host = hostOf(t.origin)
        val text = when {
            have != null -> a.getString(R.string.pw_update_q, t.user.ifEmpty { host })
            t.user.isEmpty() -> a.getString(R.string.pw_save_q_site, host)
            else -> a.getString(R.string.pw_save_q, t.user)
        }
        show(a, SecretsBar.SAVE, text, listOf(
            R.string.pw_never to { Secrets.setNever(a, Secrets.never(a) + t.origin) },
            (if (have != null) R.string.pw_update else R.string.pw_save) to { save(a, t) },
        ).drop(if (have != null) 1 else 0)) {}
    }

    private fun save(a: Activity, t: Typed) =
        Secrets.unlock(a, a.getString(R.string.pw_save_title), hostOf(t.origin), CancellationSignal(), { byUser -> if (!byUser) Secrets.say(a, a.getString(R.string.pk_failed)) }) { opened ->
            val new = Secrets.close(SecretsFile.Password(t.origin, t.user, t.password, System.currentTimeMillis()), opened)
            val ok = Secrets.savePasswords(a, Secrets.merged(Secrets.passwords(a), listOf(new)))
            Secrets.say(a, a.getString(if (ok) R.string.pw_saved else R.string.pk_failed))
        }

    // ---- Filling ----

    private fun offerToFill(p: Page) {
        val b = bar?.takeIf { it.isShown }
        // An offer to save is not pushed away by the next page.
        if (b?.kind == SecretsBar.SAVE && b.activity === p.activity) return
        val mine = if (p.fill && p.doc != closedFor && !AppLock.isCovered(p.activity)) Secrets.passwords(p.activity).filter { it.origin == p.origin }.sortedByDescending { it.created } else emptyList()
        if (mine.isEmpty()) { b?.hide(); return }
        val a = p.activity
        val text = if (mine.size == 1) a.getString(R.string.pk_sign_in, hostOf(p.origin)) + (if (mine[0].user.isEmpty()) "" else "\n" + mine[0].user) else a.getString(R.string.pk_sign_in, hostOf(p.origin))
        show(a, SecretsBar.FILL, text, listOf((if (mine.size == 1) R.string.pw_fill else R.string.pw_choose) to {
            if (mine.size == 1) fill(p, mine[0])
            else AlertDialog.Builder(a).setTitle(a.getString(R.string.pk_sign_in, hostOf(p.origin)))
                .setItems(mine.map { it.user.ifEmpty { hostOf(it.origin) } }.toTypedArray()) { _, i -> fill(p, mine[i]) }.show().also { SecretsWindow.track(it) }
        })) { closedFor = p.doc }
    }

    private fun fill(p: Page, s: Secrets.Password) {
        val a = p.activity
        Secrets.unlock(a, a.getString(R.string.pk_sign_in, hostOf(p.origin)), s.user, CancellationSignal(), { byUser -> if (byUser) offerToFill(p) else Secrets.say(a, a.getString(R.string.pk_failed)) }) { opened ->
            // The page may have moved on to its password field meanwhile (the same page, another message).
            val now = page?.takeIf { it.doc == p.doc } ?: p
            val o = JSONObject().put("user", s.user)
            if (now.password) o.put("password", Secrets.open(s, opened).password)
            runCatching { now.reply.postMessage(o.toString()) }
        }
    }

    // ---- The bar ----

    private fun show(a: Activity, kind: Int, text: String, actions: List<Pair<Int, () -> Unit>>, closed: () -> Unit) {
        bar?.hide()
        val root = a.findViewById<android.view.ViewGroup>(android.R.id.content)?.getChildAt(0) as? FrameLayout ?: return
        bar = SecretsBar(a, kind, text, actions, closed).also { it.showIn(root) }
    }

    /** The app was left: what was typed is not kept past it, and no offer waits over its lock. */
    fun onLeft(a: Activity) {
        if (page?.activity !== a) return
        main.removeCallbacks(decide)
        typed = null; name = null
        bar?.hide()
    }

    /** Back in the app: the page still has its form, and it will not say so again. */
    fun onBack(a: Activity) { page?.takeIf { it.activity === a }?.let { p -> AppLock.whenOpen(a) { if (page === p) offerToFill(p) } } }

    /** The screen is gone, and its page with it. */
    fun closed(a: Activity) { if (page?.activity === a) { onLeft(a); page = null }; if (bar?.activity === a) bar = null }

    fun hostOf(origin: String): String = android.net.Uri.parse(origin).let { it.host.orEmpty().removePrefix("www.") + (if (it.port != -1) ":${it.port}" else "") }

    /** The page's side (tested on many kinds of forms outside the app). */
    private val SCRIPT = """
        (function(){
          var port = window.wrappliPasswords;
          if (window.top !== window || !port || window.__wrappliPasswords || !/^https?:$/.test(location.protocol)) return;
          Object.defineProperty(window, '__wrappliPasswords', { value: true });
          var secret = new WeakSet(), told = null, sent = '', timer = 0, doc = Math.random().toString(36).slice(2);
          function send(o){ o.d = doc; port.postMessage(JSON.stringify(o)); }
          // Every field of the page, those inside components too (open shadow roots).
          function fields(){
            var out = [];
            (function walk(root){
              root.querySelectorAll('*').forEach(function(e){ if (e.tagName === 'INPUT') out.push(e); else if (e.shadowRoot) walk(e.shadowRoot); });
            })(document);
            return out.filter(function(e){
              if (e.type === 'password') secret.add(e);
              if (e.disabled || e.readOnly) return false;
              var r = e.getBoundingClientRect(); if (r.width < 8 || r.height < 8) return false;
              var s = getComputedStyle(e); return s.visibility !== 'hidden' && s.opacity !== '0';
            });
          }
          function hint(e){ return (e.getAttribute('autocomplete') || '').toLowerCase(); }
          function isName(e){ return !secret.has(e) && /^(text|email|tel)$/.test(e.type) && !/one-time-code|cc-|search/.test(hint(e)); }
          function look(){
            var all = fields(), p = all.filter(function(e){ return secret.has(e); }), first = p[0], name = null;
            if (first) {
              var before = all.slice(0, all.indexOf(first)).filter(function(e){ return isName(e) && (!first.form || !e.form || e.form === first.form); });
              name = before.filter(function(e){ return /username|email/.test(hint(e)); }).pop() || before.pop() || null;
            } else name = all.filter(function(e){ return isName(e) && (/username/.test(hint(e)) || /^(username|user|login|identifier|loginfmt)$/i.test(e.name || e.id)); })[0] || null;
            // Choosing a password, not giving it: two fields for the new one, or the site says so.
            return { p: p, name: name, fresh: !!first && (/new-password/.test(hint(first)) || p.length > 1) };
          }
          // What the page has now: a password to give, a name to give, or neither.
          function tell(){
            timer = 0;
            var l = look(), now = { k: 'form', p: l.p.length > 0, u: !!l.name, fill: !l.fresh && !!(l.p.length || l.name) }, s = JSON.stringify(now);
            if (s !== told) { told = s; send(now); }
          }
          function soon(ms){ if (!timer) timer = setTimeout(tell, ms); }
          // Sent (perhaps): what was typed. Whether the site took it shows in what comes next.
          function given(){
            var l = look(), full = l.p.filter(function(e){ return e.value; }), user = l.name ? l.name.value.trim() : '';
            if (!full.length) { if (user && !l.p.length) send({ k: 'user', user: user }); return; }
            var fresh = full.filter(function(e){ return /new-password/.test(hint(e)); });
            // Changing a password: old, new, new again. The new one is what counts.
            var e = fresh[0] || (full.length > 1 ? full[full.length - 1] : full[0]), s = user + '\n' + e.value;
            if (s === sent) return;
            sent = s; send({ k: 'given', user: user, password: e.value });
          }
          document.addEventListener('submit', given, true);
          document.addEventListener('keydown', function(e){ if (e.key === 'Enter' && e.composedPath()[0].tagName === 'INPUT') given(); }, true);
          document.addEventListener('click', function(e){
            if (e.composedPath().some(function(x){ return x.tagName && (x.tagName === 'BUTTON' || (x.tagName === 'INPUT' && /submit|button|image/.test(x.type)) || (x.getAttribute && x.getAttribute('role') === 'button')); })) given();
          }, true);
          document.addEventListener('input', function(){ sent = ''; }, true);
          document.addEventListener('focusin', function(){ soon(100); }, true);
          function put(e, v){
            e.focus();
            Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(e, v);
            e.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
            e.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
          }
          port.onmessage = function(e){
            var m = JSON.parse(e.data), l = look(); if (l.fresh) return;
            if (l.name && m.user) put(l.name, m.user);
            if (l.p[0] && m.password) put(l.p[0], m.password);
          };
          function start(){
            new MutationObserver(function(){ soon(400); }).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['type', 'style', 'class', 'hidden', 'disabled'] });
            soon(600);
          }
          if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
          // Back to a page kept whole: it says again what it has.
          window.addEventListener('pageshow', function(e){ if (e.persisted) { told = null; soon(100); } });
        })();
    """.trimIndent()
}
