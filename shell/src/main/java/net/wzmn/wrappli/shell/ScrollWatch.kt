package net.wzmn.wrappli.shell

import android.net.Uri
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView

/**
 * Tells which way the page scrolls, for the floating menu button: "up" (or at the top) and
 * "down". Many sites scroll an inner element, not the page, so the WebView's own scroll position
 * is not enough: a small script listens to every scroll event (capture phase) and reports changes
 * of direction through a [WebMessagePort] (no JavaScript interface: the page can only send these
 * two words, which only show or hide the button).
 */
class ScrollWatch(private val onDirection: (up: Boolean) -> Unit) {
    /** Installs the script in the page now loaded in [view] and hands it a new port. */
    fun attach(view: WebView) {
        val url = view.url?.let(Uri::parse)?.takeIf { it.scheme == "https" } ?: return
        val channel = view.createWebMessageChannel()
        channel[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                when (message.data) {
                    "up" -> onDirection(true)
                    "down" -> onDirection(false)
                }
            }
        })
        view.evaluateJavascript(SCRIPT) {
            view.postWebMessage(WebMessage(TOKEN, arrayOf(channel[1])), Uri.parse("https://${url.authority}"))
        }
    }

    private companion object {
        const val TOKEN = "wrappli-scroll"
        /** Pixels of scrolling in one direction before the button reacts. */
        const val STEP = 24

        val SCRIPT = """
            (function(){
              if (window.__wrappliScroll) return; window.__wrappliScroll = true;
              var port = null, sent = '', last = new WeakMap(), acc = 0, cur = null;
              function send(s){ if (port && s !== sent) { sent = s; port.postMessage(s); } }
              window.addEventListener('message', function(e){
                if (e.data === '$TOKEN' && e.ports && e.ports[0]) { port = e.ports[0]; sent = ''; e.stopImmediatePropagation(); }
              }, true);
              document.addEventListener('scroll', function(e){
                var el = (e.target === document) ? (document.scrollingElement || document.documentElement) : e.target;
                if (!el || typeof el.scrollTop !== 'number') return;
                // Only the page's main scrolling area: small lists, menus and pop-ups inside the
                // page scroll (and reach their top) without the user scrolling the page.
                if (el.clientHeight < window.innerHeight * 0.5) return;
                var y = el.scrollTop, p = last.has(el) ? last.get(el) : y; last.set(el, y);
                if (el !== cur) { cur = el; acc = 0; }
                var d = y - p;
                if (d === 0) return;
                if (y <= 0 && d < 0) { acc = 0; send('up'); return; }
                acc = (d > 0) === (acc > 0) ? acc + d : d;
                if (acc > $STEP) send('down'); else if (acc < -$STEP) send('up');
              }, {capture: true, passive: true});
              // Back at the top without a scroll event (a single-page site swapped its scrolling
              // area, or jumped to the top of a new screen): the button would stay hidden, with
              // no way to scroll up to bring it back.
              // Looked at after what can cause that, not all the time: a page that is only read lets the phone sleep.
              function atTop(){
                if (sent !== 'down') return;
                if (!cur || !cur.isConnected || cur.scrollTop <= 0 || cur.clientHeight < window.innerHeight * 0.5) { acc = 0; send('up'); }
              }
              function soon(){ if (sent === 'down') { setTimeout(atTop, 250); setTimeout(atTop, 1200); } }
              ['click', 'popstate', 'hashchange'].forEach(function(t){ window.addEventListener(t, soon, true); });
              // A finger pulling the page down where it cannot scroll up any further.
              var ty = null;
              document.addEventListener('touchstart', function(e){ ty = e.touches.length === 1 ? e.touches[0].clientY : null; }, {capture: true, passive: true});
              document.addEventListener('touchmove', function(e){
                if (ty === null || sent !== 'down' || e.touches.length !== 1) return;
                if (e.touches[0].clientY - ty > $STEP * 2 && (!cur || cur.scrollTop <= 0)) send('up');
              }, {capture: true, passive: true});
            })();
        """.trimIndent()
    }
}
