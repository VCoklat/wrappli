package net.wzmn.wrappli.shell

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.ActionMode
import android.view.ContextMenu
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView
import net.wzmn.wrappli.webmanifest.Json

/**
 * What a long press on the page offers: a link, a picture, a video, and what the extensions add
 * (chrome.contextMenus), each extension under its own name. On text there is no menu: it gets selected.
 */
class LongPressMenu(
    private val activity: MainActivity,
    private val downloads: Downloads,
    private val openWindow: (Uri) -> Unit,
    private val openBrowser: (Uri) -> Unit,
    private val copy: (String) -> Unit,
    private val share: (String) -> Unit,
) {
    /** What the page says is under the finger. */
    class Under(val text: Boolean = false, val editable: Boolean = false, val selection: String = "", val link: String = "", val linkText: String = "", val src: String = "", val media: String = "", val page: String = "")

    /** The answer for the press being handled: the menu is asked for again with it. */
    private var answered: Under? = null

    fun create(menu: ContextMenu, v: View) {
        val web = v as? WebView ?: return
        val hit = web.hitTestResult
        val type = hit.type
        val image = type == WebView.HitTestResult.IMAGE_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
            val url = web(hit.extra) ?: return
            // Now, or Android selects the link's text; the rest of what is under the finger comes a moment later.
            var under = Under(link = url, page = web.url.orEmpty())
            ask(web) { u -> under = Under(link = url, linkText = u.linkText, selection = u.selection, page = under.page) }
            linkItems(menu, web, url) { under }
            extensionItems(menu, web) { under }
            return
        }
        if (!image && type != WebView.HitTestResult.UNKNOWN_TYPE) return
        // The engine finds an image near the finger even when the finger is on text (a caption over
        // a picture, a card with a background image), and its menu then took the place of selecting
        // the text. So first ask the page what is right under the finger; on text, no menu.
        val under = answered
        if (under == null) {
            ask(web) { u ->
                Log.i("Wrappli", "long press: engine $type, page ${u.media.ifEmpty { "nothing" }}${if (u.text) ", text" else ""}")
                if (u.text || u.editable || !web.isAttachedToWindow) return@ask
                answered = u
                try { web.showContextMenu() } finally { answered = null }
            }
            return
        }
        // The engine's own answer for a picture also finds one under a transparent cover.
        val src = (if (image) hit.extra?.takeIf { web(it) != null } else null) ?: under.src.takeIf { image || under.media.isNotEmpty() }.orEmpty()
        val media = if (image) "image" else under.media
        val at = Under(link = under.link, linkText = under.linkText, src = src, media = media, selection = under.selection, page = under.page)
        if (media == "image") {
            menu.setHeaderTitle(web(src) ?: under.link)
            if (type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE && web(under.link) != null) linkItems(menu, web, under.link) { at }
            if (src.isNotEmpty()) imageItems(menu, web, src)
        } else if (media == "video" && web(src) != null) {
            menu.setHeaderTitle(src)
            item(menu, R.string.download_video) { download(web, src) }
            item(menu, R.string.copy_video_address) { copy(src) }
        }
        extensionItems(menu, web) { at }
    }

    private fun item(menu: ContextMenu, title: Int, action: () -> Unit) { menu.add(title).setOnMenuItemClickListener { action(); true } }

    private fun web(url: String?) = url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }

    private fun linkItems(menu: ContextMenu, web: WebView, url: String, under: () -> Under) {
        menu.setHeaderTitle(url)
        item(menu, R.string.open_in_new_window) { openWindow(Uri.parse(url)) }
        item(menu, R.string.copy_link_address) { copy(url) }
        item(menu, R.string.copy_link_text) { copy(under().linkText.ifEmpty { url }) }
        item(menu, R.string.download_link) { download(web, url) }
        item(menu, R.string.share_link) { share(url) }
        item(menu, R.string.open_in_browser) { openBrowser(Uri.parse(url)) }
    }

    private fun imageItems(menu: ContextMenu, web: WebView, src: String) {
        val address = web(src) != null
        if (address) item(menu, R.string.open_image) { openWindow(Uri.parse(src)) }
        item(menu, R.string.download_image) { download(web, src) }
        // One the page made itself (blob:) can only be read by the page: it is saved, not handed on.
        if (!src.startsWith("blob:")) {
            item(menu, R.string.copy_image) { picture(web, src) { uri -> activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newUri(activity.contentResolver, activity.title, uri)) } }
            item(menu, R.string.share_image) {
                picture(web, src) { uri ->
                    val send = Intent(Intent.ACTION_SEND).setType(activity.contentResolver.getType(uri) ?: "image/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    send.clipData = ClipData.newRawUri(null, uri)
                    activity.startActivity(Intent.createChooser(send, null))
                }
            }
        }
        if (address) item(menu, R.string.copy_image_address) { copy(src) }
    }

    private fun download(web: WebView, url: String) = downloads.start(web, url, web.settings.userAgentString, null, null)

    private fun picture(web: WebView, src: String, then: (Uri) -> Unit) = downloads.picture(web, src) { if (!activity.isFinishing && !activity.isDestroyed) then(it) }

    // ---- extensions ----

    private fun extensionItems(menu: ContextMenu, web: WebView, under: () -> Under) {
        for (id in Extensions.withMenu(under())) item2(menu, Extensions.nameOf(id) ?: continue) { choose(web, id, null, under()) }
    }

    private fun item2(menu: ContextMenu, title: String, action: () -> Unit) { menu.add(title).setOnMenuItemClickListener { action(); true } }

    /** What the extensions offer for selected text, in Android's bar over it. */
    fun selectionItems(web: WebView, menu: Menu, mode: ActionMode) {
        // Which ones show does not depend on the text itself; it is read when one is chosen.
        for (id in Extensions.withMenu(Under(selection = "…", page = web.url.orEmpty()))) {
            val at = id.hashCode()
            menu.removeItem(at)
            menu.add(Menu.NONE, at, 200, Extensions.nameOf(id) ?: continue).setShowAsActionFlags(MenuItem.SHOW_AS_ACTION_NEVER).setOnMenuItemClickListener {
                ask(web) { u -> choose(web, id, null, Under(selection = u.selection, page = u.page)); mode.finish() }
                true
            }
        }
    }

    /** The items of one extension, or those under its item [parent]. */
    private fun choose(web: WebView, id: String, parent: String?, under: Under) {
        val items = Extensions.menuItems(id, parent, under).ifEmpty { return }
        AlertDialog.Builder(activity).setTitle(Extensions.nameOf(id))
            .setItems(items.map { it.title }.toTypedArray()) { _, i ->
                val it = items[i]
                if (it.hasMore) choose(web, id, it.id, under) else if (it.enabled) Extensions.menuClicked(web, id, it.id, under)
            }.show()
    }

    private fun ask(web: WebView, then: (Under) -> Unit) {
        val x = (web as? ShellWebView)?.downX ?: return
        val y = web.downY
        web.evaluateJavascript(script(x, y)) { r ->
            val m = runCatching { Json.parseObject(Json.parse(r) as String) }.getOrNull() ?: return@evaluateJavascript
            fun s(k: String) = m[k] as? String ?: ""
            then(Under(m["text"] == true, m["editable"] == true, s("selection"), s("link"), s("linkText"), s("src"), s("media"), s("page")))
        }
    }

    internal companion object {
        /** What is at a point of the WebView (its pixels). */
        fun script(x: Float, y: Float): String = """
            (function(px, py){
              var vv = window.visualViewport, s = vv ? vv.scale : 1, r = window.devicePixelRatio || 1;
              var x = (vv ? vv.offsetLeft : 0) + px / (r * s), y = (vv ? vv.offsetTop : 0) + py / (r * s);
              function text(){
                var c = document.caretRangeFromPoint && document.caretRangeFromPoint(x, y);
                if (!c || c.startContainer.nodeType !== 3) return false;
                var t = c.startContainer, o = c.startOffset, slack = 4;
                // The characters on both sides of the caret: is one of them under the point?
                for (var i = Math.max(0, o - 1); i <= Math.min(t.length - 1, o); i++) {
                  if (!/\S/.test(t.data.charAt(i))) continue;
                  var g = document.createRange(); g.setStart(t, i); g.setEnd(t, i + 1);
                  var b = g.getBoundingClientRect();
                  if (x >= b.left - slack && x <= b.right + slack && y >= b.top - slack && y <= b.bottom + slack) {
                    var st = getComputedStyle(t.parentElement);
                    return st.userSelect !== 'none' && st.webkitUserSelect !== 'none' && st.visibility !== 'hidden';
                  }
                }
                return false;
              }
              function at(root){ var e = root.elementFromPoint(x, y); while (e && e.shadowRoot) { var i = e.shadowRoot.elementFromPoint(x, y); if (!i || i === e) break; e = i; } return e; }
              function up(e, sel){ while (e) { var f = e.closest && e.closest(sel); if (f) return f; var n = e.getRootNode && e.getRootNode(); e = n && n.host; } return null; }
              var e = at(document), a = up(e, 'a[href]'), out = {text: text(), page: location.href};
              out.editable = !!(e && (e.isContentEditable || up(e, 'input,textarea,select')));
              out.selection = String(getSelection() || '').slice(0, 2000);
              if (a) { out.link = String(a.href && a.href.baseVal !== undefined ? a.href.baseVal : a.href); out.linkText = (a.innerText || '').trim().slice(0, 2000); }
              function find(){
                var all = document.elementsFromPoint(x, y), i;
                if (all[0] && all[0].nodeName === 'IMG') return all[0];
                // A video is mostly under the player's own buttons.
                for (i = 0; i < all.length; i++) if (/^(VIDEO|AUDIO)$/.test(all[i].nodeName)) return all[i];
                // A picture under clear layers counts, down to the first solid one: the rule Chromium's own
                // menu follows (context_menu_controller.cc, GetContextMenuNodeWithImageContents).
                for (i = 0; i < all.length; i++) {
                  if (all[i].nodeName === 'IMG') return all[i];
                  if (/^rgb\(/.test(getComputedStyle(all[i]).backgroundColor)) return null;
                }
                return null;
              }
              var m = e && e.nodeName === 'IMG' ? e : find();
              // Facebook shuts its pictures to touch (pointer-events: none), and then nobody finds them.
              // For this one look they are open; the page neither paints nor runs in between.
              if (!m && !out.text && !out.editable) try {
                var own = document.adoptedStyleSheets, open = new CSSStyleSheet();
                open.replaceSync('*{pointer-events:auto!important}');
                document.adoptedStyleSheets = Array.from(own).concat(open);
                try { m = find(); } finally { document.adoptedStyleSheets = Array.from(own).filter(function(o){ return o !== open; }); }
              } catch (err) {}
              if (m) {
                var src = String(m.currentSrc || m.src || '');
                if (src.length < 20000000) { out.src = src; out.media = m.nodeName === 'IMG' ? 'image' : m.nodeName.toLowerCase(); }
              }
              return JSON.stringify(out);
            })($x, $y)
        """.trimIndent()
    }
}
