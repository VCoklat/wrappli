package net.wzmn.wrappli.shell

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Tells the app's own site that it runs as an installed app, as an installed web app in a
 * browser does: `matchMedia('(display-mode: standalone)')` (or `fullscreen` without bars) matches,
 * `browser` does not. The WebView always answers `browser`, and some sites offer things only to an
 * installed app: Instagram asks for notifications only then (checked 2026-12-14).
 *
 * Only scripts are told: the site's style sheets (`@media (display-mode: …)`) still see `browser`.
 */
object DisplayMode {
    private fun script(mode: String) = """
        (function(){
          if (window.__wrappliDisplayMode) return; window.__wrappliDisplayMode = true;
          var mode = '$mode', mm = window.matchMedia;
          var re = /\(\s*display-mode\s*:\s*([a-z-]+)\s*\)/gi;
          window.matchMedia = function(q){
            var s = String(q);
            if (!/display-mode/i.test(s)) return mm.apply(this, arguments);
            // Each (display-mode: x) becomes a feature that is always true or always false.
            var r = mm.call(this, s.replace(re, function(_, m){ return m.toLowerCase() === mode ? '(min-width: 0px)' : '(max-width: -1px)'; }));
            try { Object.defineProperty(r, 'media', { get: function(){ return s; } }); } catch (e) {}
            return r;
          };
        })();
    """.trimIndent()

    fun install(w: WebView, config: ShellConfig) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val origins = listOf(config.startUrl, config.scope).mapNotNull { u ->
            val host = u.host ?: return@mapNotNull null
            "${u.scheme}://$host${if (u.port != -1) ":${u.port}" else ""}"
        }.toSet()
        runCatching { WebViewCompat.addDocumentStartJavaScript(w, script(if (config.fullScreen) "fullscreen" else "standalone"), origins) }
    }
}
