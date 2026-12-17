package net.wzmn.wrappli.shell

import android.net.Uri
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.wzmn.wrappli.webmanifest.Json

/**
 * What the page is playing, for Android's "now playing" card ([MediaService]) and the floating
 * window (picture-in-picture). A page script reports audible audio or video starting and stopping
 * (with the title the site gives in its Media Session, else the page title) through a
 * [WebMessagePort], and takes play/pause/next/previous back. The floating window is for full-screen
 * video only, as in Chrome: the WebView's full-screen view already holds just the video. Muted videos (a feed's silent
 * autoplay) do not count, as in Chrome. The cover, album and position are the site's own Media Session
 * ones when it gives them, as in Chrome; without a position of its own, the player's.
 *
 * Every frame is watched, not only the page: a video embedded from another site (an X post or a
 * YouTube player on a forum page) plays in that site's frame, which the page cannot see into; it
 * got neither the card nor the floating window (2026-12-01). Each frame reports through a message
 * listener ([install]), and the card's buttons go back to the frame that is playing. A frame can
 * only claim that something plays: the worst a lying one does is show the card or let the
 * full-screen view float.
 */
class MediaWatch(private val onState: (State) -> Unit) {
    class State(
        val playing: Boolean,
        val video: Boolean,
        val width: Int,
        val height: Int,
        val title: String,
        val artist: String,
        val hasNext: Boolean,
        val hasPrevious: Boolean,
        val album: String = "",
        /** Address of the cover picture (https or data:), "" without one. */
        val artwork: String = "",
        /** In milliseconds; -1 when not known (a live stream). */
        val position: Long = -1,
        val duration: Long = -1,
        val rate: Float = 1f,
    )

    /** The frame playing now, for the card's buttons; null: the page itself (or nothing). */
    private var playingFrame: JavaScriptReplyProxy? = null
    private var installed = false

    /** Watches every frame of [view], from the start of each page. Without support, [attach] does the page only. */
    fun install(view: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching {
            WebViewCompat.addWebMessageListener(view, BRIDGE, setOf("*")) { _, message, _, _, reply ->
                val m = runCatching { Json.parseObject(message.data ?: "") }.getOrNull() ?: return@addWebMessageListener
                val playing = m["state"] == "playing"
                // A pause from a frame other than the one playing changes nothing.
                if (!playing && playingFrame != null && reply !== playingFrame) return@addWebMessageListener
                playingFrame = if (playing) reply else null
                onState(state(m))
            }
            WebViewCompat.addDocumentStartJavaScript(view, SCRIPT, setOf("*"))
            installed = true
        }
    }

    /** play, pause, nexttrack, previoustrack, seekto:<seconds>, to the frame that is playing. */
    fun control(view: WebView, action: String) {
        val frame = playingFrame
        if (installed && frame != null) runCatching { frame.postMessage(action) } else Companion.control(view, action)
    }

    private fun state(m: Map<String, Any?>): State {
        fun num(k: String) = (m[k] as? Number)?.toInt() ?: 0
        return State(
            playing = m["state"] == "playing",
            video = m["video"] == true,
            width = num("w"), height = num("h"),
            title = (m["title"] as? String).orEmpty().take(200),
            artist = (m["artist"] as? String).orEmpty().take(200),
            hasNext = m["next"] == true, hasPrevious = m["previous"] == true,
            album = (m["album"] as? String).orEmpty().take(200),
            artwork = (m["art"] as? String).orEmpty().takeIf { it.startsWith("https://") || it.startsWith("data:image/") }.orEmpty(),
            position = millis(m["pos"]), duration = millis(m["dur"]),
            rate = (m["rate"] as? Number)?.toFloat()?.takeIf { it > 0f && it <= 16f } ?: 1f,
        )
    }

    private fun millis(v: Any?): Long = (v as? Number)?.toDouble()?.takeIf { it >= 0 && it < 1e7 }?.let { (it * 1000).toLong() } ?: -1

    fun attach(view: WebView) {
        if (installed) return
        val url = view.url?.let(Uri::parse)?.takeIf { it.scheme == "https" } ?: return
        val channel = view.createWebMessageChannel()
        channel[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                val m = runCatching { Json.parseObject(message.data ?: return) }.getOrNull() ?: return
                onState(state(m))
            }
        })
        view.evaluateJavascript(SCRIPT) {
            view.postWebMessage(WebMessage(TOKEN, arrayOf(channel[1])), Uri.parse("https://${url.authority}"))
        }
    }

    companion object {
        private const val TOKEN = "wrappli-media"
        private const val BRIDGE = "__wrappliMediaBridge"

        /** play, pause, nexttrack, previoustrack: the site's own handler if it set one. */
        fun control(view: WebView, action: String) =
            view.evaluateJavascript("window.__wrappliMedia && window.__wrappliMedia.control(${Json.write(action)})", null)

        private val SCRIPT = """
            (function(){
              var M = window.__wrappliMedia;
              if (!M) {
                M = window.__wrappliMedia = {el: null, port: null, handlers: {}};
                // The engine has no Media Session in an app (Chrome does): sites then have no one to give
                // the title, artist and cover to. Ours keeps what they say; the card is the app's.
                if (window.isSecureContext && !('mediaSession' in navigator)) {
                  var MD = window.MediaMetadata = class MediaMetadata {
                    constructor(i) {
                      i = i || {};
                      this.title = String(i.title || ''); this.artist = String(i.artist || ''); this.album = String(i.album || '');
                      this.artwork = Array.from(i.artwork || [], function(a){ return {src: new URL(a.src, document.baseURI).href, sizes: String(a.sizes || ''), type: String(a.type || '')}; });
                    }
                  };
                  var data = null;
                  var MS = window.MediaSession = class MediaSession {
                    get metadata() { return data; }
                    set metadata(v) { if (v !== null && !(v instanceof MD)) throw new TypeError('not a MediaMetadata'); data = v; }
                    setActionHandler() {}
                    setPositionState() {}
                    setMicrophoneActive() {}
                    setCameraActive() {}
                  };
                  var own = new MS(); own.playbackState = 'none';
                  Object.defineProperty(Navigator.prototype, 'mediaSession', {configurable: true, enumerable: true, get: function(){ return own; }});
                }
                var ms = navigator.mediaSession;
                if (ms && ms.setActionHandler) {
                  var set = ms.setActionHandler.bind(ms);
                  ms.setActionHandler = function(a, h){ M.handlers[a] = h; M.soon(); return set(a, h); };
                }
                // The next song of a list often starts with no event of the player: the site changes the details.
                var md0 = ms && Object.getOwnPropertyDescriptor(MediaSession.prototype, 'metadata');
                if (md0 && md0.set) Object.defineProperty(ms, 'metadata', {configurable: true, enumerable: true,
                  get: function(){ return md0.get.call(ms); }, set: function(v){ md0.set.call(ms, v); M.soon(); }});
                if (ms && ms.setPositionState) {
                  var sps = ms.setPositionState.bind(ms);
                  ms.setPositionState = function(p){
                    var r = sps.apply(null, arguments);
                    M.pos = p && p.duration > 0 ? {d: p.duration, p: p.position || 0, r: p.playbackRate || 1, at: performance.now()} : null;
                    M.soon(); return r;
                  };
                }
                // Several changes at once are told once.
                M.soon = function(){
                  if (M.timer || !M.state) return;
                  M.timer = setTimeout(function(){ M.timer = 0; if (M.state) M.send(M.state); }, 250);
                };
                // The cover: the largest up to 1024 px, else the last one named (the largest, by custom).
                M.art = function(md){
                  var best = null, size = 0;
                  [].forEach.call(md && md.artwork || [], function(a){
                    var n = parseInt(a.sizes, 10) || 1;
                    if (a.src && n <= 1024 && n >= size) { best = a.src; size = n; }
                  });
                  if (!best) return '';
                  if (best.indexOf('blob:') !== 0) return best;
                  if (M.blob === best) return M.blobData || '';
                  M.blob = best; M.blobData = '';
                  fetch(best).then(function(r){ return r.blob(); }).then(function(b){
                    if (b.size > 3000000) return;
                    var f = new FileReader(); f.onload = function(){ if (M.blob === best) { M.blobData = f.result; M.soon(); } }; f.readAsDataURL(b);
                  }).catch(function(){});
                  return '';
                };
                function audible(el){ return el && !el.muted && el.volume > 0; }
                M.send = function(state){
                  var el = M.el; if (!M.port || !el) return;
                  M.state = state;
                  var P = M.pos, d = P ? P.d : el.duration, r = P ? P.r : el.playbackRate;
                  var p = P ? Math.min(P.d, P.p + (state === 'playing' ? (performance.now() - P.at) / 1000 * P.r : 0)) : el.currentTime;
                  if (!isFinite(d) || !(d > 0)) { d = -1; p = -1; }
                  var md = navigator.mediaSession && navigator.mediaSession.metadata;
                  var v = el.tagName === 'VIDEO';
                  M.port.postMessage(JSON.stringify({state: state, video: v, w: v ? el.videoWidth : 0, h: v ? el.videoHeight : 0,
                    title: (md && md.title) || document.title || '', artist: (md && md.artist) || '',
                    album: (md && md.album) || '', art: M.art(md), pos: p, dur: d, rate: r,
                    next: !!M.handlers.nexttrack, previous: !!M.handlers.previoustrack}));
                };
                // Every player is heard once: from the page, and from the player itself ([hear]).
                var seen = new WeakSet(), heard = new WeakSet();
                function once(f){ return function(e){ if (!seen.has(e)) { seen.add(e); f(e); } }; }
                var on = {
                  playing: function(e){
                    if (!(e.target instanceof HTMLMediaElement) || !audible(e.target)) return;
                    M.el = e.target; M.send('playing');
                  },
                  volumechange: function(e){
                    var el = e.target; if (!(el instanceof HTMLMediaElement) || el.paused) return;
                    if (audible(el)) { M.el = el; M.send('playing'); } else if (el === M.el) M.send('paused');
                  }
                };
                ['pause', 'ended', 'emptied'].forEach(function(t){ on[t] = function(e){ if (e.target === M.el) M.send('paused'); }; });
                ['seeked', 'ratechange', 'durationchange'].forEach(function(t){ on[t] = function(e){ if (e.target === M.el) M.soon(); }; });
                Object.keys(on).forEach(function(t){ on[t] = once(on[t]); document.addEventListener(t, on[t], true); });
                // A player kept out of the page (music sites: new Audio(), createElement) or in a shadow
                // tree: the page never sees its events.
                function hear(el){ if (heard.has(el)) return; heard.add(el); Object.keys(on).forEach(function(t){ el.addEventListener(t, on[t]); }); }
                ['play', 'load'].forEach(function(k){
                  var was = HTMLMediaElement.prototype[k];
                  HTMLMediaElement.prototype[k] = function(){ hear(this); return was.apply(this, arguments); };
                });
                M.control = function(a){
                  if (a.indexOf('seekto:') === 0) {
                    var to = parseFloat(a.slice(7));
                    if (M.handlers.seekto) { try { M.handlers.seekto({action: 'seekto', seekTime: to}); return; } catch (e) {} }
                    if (M.el) M.el.currentTime = to;
                    return;
                  }
                  if (M.handlers[a]) { try { M.handlers[a]({action: a}); return; } catch (e) {} }
                  if (!M.el) return;
                  if (a === 'play') M.el.play(); else if (a === 'pause') M.el.pause();
                };
                // Every frame (install): the app's listener object, in place of a port.
                var B = window.$BRIDGE;
                if (B) { M.port = B; B.onmessage = function(e){ M.control(e.data); }; }
                window.addEventListener('message', function(e){
                  if (e.data === '$TOKEN' && e.ports && e.ports[0]) {
                    M.port = e.ports[0]; e.stopImmediatePropagation();
                    if (M.el && !M.el.paused && audible(M.el)) M.send('playing');
                  }
                }, true);
              }
            })();
        """.trimIndent()
    }
}
