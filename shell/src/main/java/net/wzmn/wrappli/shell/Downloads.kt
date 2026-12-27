package net.wzmn.wrappli.shell

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import android.app.Activity
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import android.widget.Toast
import net.wzmn.wrappli.webmanifest.Json
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Files the site offers for download, saved to the phone's Downloads folder.
 *
 * The app downloads them itself, not through Android's DownloadManager: that runs in a system
 * process of its own, which does not go through this app's VPN tunnel (RethinkDNS routes per
 * app) and has none of its sign-ins. Here the request carries the app's cookies and leaves
 * through its own network. Saved through MediaStore, so no storage permission (only Android 9 needs it).
 *
 * The WebView hands over only an address. Two kinds need the page's help ([DownloadHooks]):
 * - `blob:` (a file the page made itself) is valid only inside that page: the page reads it and
 *   sends it in base64 chunks through a [WebMessagePort].
 *
 * A download that answers a POST form is not supported: the WebView has already sent the form
 * when it hands over the address, and getting the file would mean sending the form a second
 * time (a payment, an order…). Never done; the user is told instead.
 */
class Downloads(private val activity: Activity) {
    private val main = Handler(Looper.getMainLooper())

    /** Android 9: the downloads that wait for the permission to save files. One question for all of them. */
    private val waiting = ArrayList<(Boolean) -> Unit>()

    /** Forwarded by the activity: the answer to that question. */
    fun onAndroidResult(requestCode: Int) {
        if (requestCode != REQUEST_STORAGE) return
        val all = waiting.toList()
        waiting.clear()
        val ok = mayWrite()
        all.forEach { it(ok) }
    }

    private fun mayWrite() = Build.VERSION.SDK_INT >= 29 ||
        activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun start(web: WebView, url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        val guessed = URLUtil.guessFileName(url, contentDisposition, mimeType)
        if (!mayWrite()) {
            waiting += { ok ->
                if (ok) start(web, url, userAgent, contentDisposition, mimeType)
                else toast(activity.getString(R.string.download_failed, guessed))
            }
            // Asked a second time while the question is open, Android would answer "no" at once.
            if (waiting.size == 1) activity.requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQUEST_STORAGE)
            return
        }
        when {
            url.startsWith("data:", ignoreCase = true) -> thread(name = "wrappli-download") { saveData(url, guessed, mimeType) }
            url.startsWith("blob:", ignoreCase = true) -> fromBlob(web, url, mimeType)
            url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true) -> {
                // The link's own file name, and the form behind the download if there was one.
                web.evaluateJavascript(DownloadHooks.query(url)) { result ->
                    val info = runCatching { Json.parseObject(Json.parse(result) as String) }.getOrNull()
                    val name = (info?.get("name") as? String)?.takeIf { it.isNotBlank() && contentDisposition.isNullOrBlank() }?.let(::safeName) ?: guessed
                    if (info?.get("post") != null) {
                        toast(activity.getString(R.string.download_after_form))
                        return@evaluateJavascript
                    }
                    val referer = web.url
                    toast(activity.getString(R.string.download_started, name))
                    thread(name = "wrappli-download") { fetch(url, userAgent, name, mimeType, referer) }
                }
            }
            else -> toast(activity.getString(R.string.download_unsupported))
        }
    }

    /** A `blob:` file, read by the page itself and sent over a message port in chunks. */
    private fun fromBlob(web: WebView, url: String, mimeType: String?) {
        val origin = Uri.parse(url.removePrefix("blob:")).let { "${it.scheme}://${it.authority}" }
        val token = "wrappli-blob-" + java.util.UUID.randomUUID()
        val channel = web.createWebMessageChannel()
        val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
        var sink: PendingFile? = null
        var name = URLUtil.guessFileName(url, null, mimeType)
        channel[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                val data = message.data ?: return
                when {
                    sink == null && data.startsWith("{") -> {
                        val h = runCatching { Json.parseObject(data) }.getOrNull() ?: return
                        val type = (h["type"] as? String)?.ifEmpty { null } ?: mimeType
                        name = (h["name"] as? String)?.takeIf { it.isNotBlank() }?.let(::safeName)
                            ?: URLUtil.guessFileName(url, null, type)
                        toast(activity.getString(R.string.download_started, name))
                        val n = name
                        sink = PendingFile(n, type)
                        writer.execute { runCatching { sink!!.open() }.onFailure { sink!!.failed = true } }
                    }
                    data.startsWith("D") -> {
                        val f = sink ?: return
                        writer.execute { if (!f.failed) runCatching { f.write(Base64.decode(data.substring(1), Base64.DEFAULT)) }.onFailure { f.failed = true } }
                    }
                    data == "END" -> {
                        val f = sink
                        writer.execute {
                            if (f != null && !f.failed && runCatching { f.finish() }.isSuccess) toast(activity.getString(R.string.download_done, f.name))
                            else { f?.abandon(); toast(activity.getString(R.string.download_failed, name)) }
                        }
                        writer.shutdown(); port.close()
                    }
                    data == "ERR" -> {
                        writer.execute { sink?.abandon() }
                        writer.shutdown(); port.close()
                        toast(activity.getString(R.string.download_failed, name))
                    }
                }
            }
        })
        web.evaluateJavascript(DownloadHooks.readBlob(url, token)) {
            web.postWebMessage(WebMessage(token, arrayOf(channel[1])), Uri.parse(origin))
        }
    }

    private fun fetch(url: String, userAgent: String?, guessed: String, mimeType: String?, referer: String?) {
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            userAgent?.let { conn.setRequestProperty("User-Agent", it) }
            CookieManager.getInstance().getCookie(url)?.let { conn.setRequestProperty("Cookie", it) }
            referer?.let { conn.setRequestProperty("Referer", it) }
            try {
                if (conn.responseCode !in 200..299) throw Exception("HTTP ${conn.responseCode}")
                // The server's own name and type, when it gives them after redirects.
                val name = conn.getHeaderField("Content-Disposition")
                    ?.let { URLUtil.guessFileName(conn.url.toString(), it, conn.contentType) }
                    // An address without a file name in it (most pictures): named after what the server sent.
                    ?: if (guessed.endsWith(".bin")) URLUtil.guessFileName(conn.url.toString(), null, conn.contentType?.substringBefore(';')?.trim()) else guessed
                val type = conn.contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() } ?: mimeType
                conn.inputStream.use { save(it, name, type) }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            toast(activity.getString(R.string.download_failed, guessed))
        }
    }

    /** The picture at [url], for copying or sharing; [then] on the main thread, only if it was read. */
    fun picture(web: WebView, url: String, then: (Uri) -> Unit) {
        val agent = web.settings.userAgentString
        val referer = web.url
        thread(name = "wrappli-picture") {
            runCatching {
                val (bytes, type) = if (url.startsWith("data:", ignoreCase = true)) dataOf(url) else {
                    val conn = URL(url).openConnection() as HttpURLConnection
                    conn.connectTimeout = 20_000
                    conn.readTimeout = 60_000
                    conn.setRequestProperty("User-Agent", agent)
                    CookieManager.getInstance().getCookie(url)?.let { conn.setRequestProperty("Cookie", it) }
                    referer?.let { conn.setRequestProperty("Referer", it) }
                    try {
                        if (conn.responseCode !in 200..299) throw Exception("HTTP ${conn.responseCode}")
                        conn.inputStream.use { it.readBytes() } to conn.contentType?.substringBefore(';')?.trim()
                    } finally { conn.disconnect() }
                }
                // A sign-in page in place of the picture is not one.
                if (type != null && !type.startsWith("image/") && type != "application/octet-stream") throw Exception(type)
                PictureProvider.keep(activity, bytes, type)
            }.onSuccess { main.post { then(it) } }.onFailure { toast(activity.getString(R.string.download_failed, activity.getString(R.string.image))) }
        }
    }

    private fun dataOf(url: String): Pair<ByteArray, String?> {
        val comma = url.indexOf(',')
        val header = url.substring(5, comma)
        val bytes = if (header.endsWith(";base64")) Base64.decode(url.substring(comma + 1), Base64.DEFAULT)
        else Uri.decode(url.substring(comma + 1)).toByteArray()
        return bytes to header.substringBefore(';').ifEmpty { null }
    }

    private fun saveData(url: String, name: String, mimeType: String?) {
        try {
            val (bytes, own) = dataOf(url)
            val type = own ?: mimeType
            save(bytes.inputStream(), if (name.endsWith(".bin") && own != null) URLUtil.guessFileName("https://x/image", null, own) else name, type)
        } catch (_: Exception) {
            toast(activity.getString(R.string.download_failed, name))
        }
    }

    /** A file name from the page: no folders, no hidden or empty names. */
    private fun safeName(n: String) = n.substringAfterLast('/').substringAfterLast('\\').trim().trimStart('.').take(200).ifEmpty { "download" }

    /** A file in Downloads written in parts, visible only once complete. */
    private inner class PendingFile(val name: String, private val type: String?) {
        @Volatile var failed = false
        private var item: Uri? = null
        /** Android 9, which has no Downloads collection: the file itself. */
        private var file: File? = null
        var out: java.io.OutputStream? = null
            private set

        fun open() {
            if (Build.VERSION.SDK_INT < 29) {
                @Suppress("DEPRECATION") val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
                val base = safeName(name)
                var f = File(dir, base)
                var n = 1
                while (!f.createNewFile()) f = File(dir, "${base.substringBeforeLast('.')} (${n++})" + base.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" })
                file = f
                out = f.outputStream()
                return
            }
            val resolver = activity.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                type?.let { put(MediaStore.Downloads.MIME_TYPE, it) }
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            item = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw Exception("no Downloads")
            out = resolver.openOutputStream(item!!)
        }
        fun write(b: ByteArray) { out!!.write(b) }
        fun finish() {
            out!!.close()
            file?.let { android.media.MediaScannerConnection.scanFile(activity.applicationContext, arrayOf(it.path), arrayOf(type), null) }
            item?.let { activity.contentResolver.update(it, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) }
        }
        fun abandon() {
            runCatching { out?.close() }
            file?.delete()
            item?.let { runCatching { activity.contentResolver.delete(it, null, null) } }
        }
    }

    private fun save(input: InputStream, name: String, mimeType: String?) {
        val f = PendingFile(name, mimeType)
        try {
            f.open()
            input.copyTo(f.out!!)
            f.finish()
        } catch (e: Exception) {
            f.abandon()
            throw e
        }
        toast(activity.getString(R.string.download_done, name))
    }

    private fun toast(text: String) = main.post { Toast.makeText(activity, text, Toast.LENGTH_LONG).show() }

    private companion object { const val REQUEST_STORAGE = 7401 }
}
