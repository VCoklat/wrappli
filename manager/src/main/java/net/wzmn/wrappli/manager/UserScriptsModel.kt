package net.wzmn.wrappli.manager

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.wzmn.wrappli.webmanifest.UserScript
import net.wzmn.wrappli.webmanifest.UserScripts
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * A script on its way into an app: being read, read ([script], with its libraries), or failed
 * ([error]). [forPackage]: the app it was added from; null asks which app.
 */
class ScriptOffer(val forPackage: String?, val script: UserScript? = null, val error: String? = null)

/** What "Check for update" found for one script. */
enum class UpdateState { CHECKING, LATEST, UPDATED, FAILED }

/**
 * The user scripts of every app ([AppStore.userScripts]): adding (from a link, a Greasy Fork page
 * or a file), on/off, update checks, removal. After each change the app is told its settings
 * changed ([changed]); it fetches the list itself ([ShellLinkProvider] "userScripts").
 */
class UserScriptsModel(private val ctx: Context, private val scope: CoroutineScope, private val changed: (String) -> Unit) {
    var offer by mutableStateOf<ScriptOffer?>(null)
    /** Bumped on every change, so the lists are read again. */
    var version by mutableIntStateOf(0)
        private set
    val updates = mutableStateMapOf<String, Pair<UpdateState, String>>()
    /** Said once after a script was added ("Added to …"). */
    var added by mutableStateOf<String?>(null)

    fun list(pkg: String): List<UserScript> = AppStore.userScripts(ctx, pkg)

    /** Reads a script for an app not made yet (a shared link's). Blocking. @return it, or what went wrong. */
    fun readNow(url: String): Pair<UserScript?, String?> =
        runCatching { read(fetch(codeUrl(url))) }.fold({ it to null }, { null to message(it) })

    fun offerUrl(url: String, pkg: String?) {
        offer = ScriptOffer(pkg)
        scope.launch {
            offer = withContext(Dispatchers.IO) {
                runCatching { ScriptOffer(pkg, read(fetch(codeUrl(url.trim())))) }
                    .getOrElse { ScriptOffer(pkg, error = message(it)) }
            }
        }
    }

    fun offerFile(uri: Uri, pkg: String?) {
        offer = ScriptOffer(pkg)
        scope.launch {
            offer = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { readMax(it, UserScripts.MAX_CODE) }
                        ?: throw IOException(ctx.getString(R.string.us_error_file))
                    ScriptOffer(pkg, read(null to bytes.decodeToString()))
                }.getOrElse { ScriptOffer(pkg, error = message(it)) }
            }
        }
    }

    private fun message(e: Throwable) = when (e) {
        is NotAScript, is TooBig -> e.message
        else -> ctx.getString(R.string.us_error_fetch, e.message ?: e.javaClass.simpleName)
    }

    private inner class NotAScript : IOException(ctx.getString(R.string.us_error_not_script))
    private inner class TooBig : IOException(ctx.getString(R.string.us_error_too_big))

    /** The script and its `@require` libraries (fetched now: the app does not reach the network for them). */
    private fun read(got: Pair<String?, String>): UserScript {
        val (source, code) = got
        val meta = UserScripts.parseMeta(code) ?: throw NotAScript()
        var total = 0
        val requires = meta.requires.map { r ->
            val url = runCatching { source?.let { URL(URL(it), r).toString() } ?: r }.getOrDefault(r)
            val lib = fetch(url).second
            total += lib.length
            if (total > UserScripts.MAX_REQUIRES) throw TooBig()
            url to lib
        }
        return UserScript(id = "", code = code, requires = requires, source = source)
    }

    /** Adds [s] to [pkg]; the same script (name and namespace) already there is replaced, kept on or off. */
    fun add(pkg: String, s: UserScript) {
        val now = System.currentTimeMillis()
        val list = list(pkg)
        val old = list.firstOrNull { it.meta.key == s.meta.key }
        val fresh = s.copy(id = old?.id ?: UUID.randomUUID().toString(), enabled = old?.enabled ?: true, added = old?.added ?: now, updated = now)
        save(pkg, if (old != null) list.map { if (it.id == old.id) fresh else it } else (list + fresh).takeLast(UserScripts.MAX_SCRIPTS))
    }

    fun setEnabled(pkg: String, id: String, on: Boolean) = save(pkg, list(pkg).map { if (it.id == id) it.copy(enabled = on) else it })

    fun remove(pkg: String, id: String) = save(pkg, list(pkg).filter { it.id != id })

    private fun save(pkg: String, list: List<UserScript>) {
        AppStore.saveUserScripts(ctx, pkg, list)
        version++
        changed(pkg)
    }

    /** Downloads the script again from where it says it updates; takes it only when its version is newer. */
    fun checkUpdate(pkg: String, id: String) {
        val s = list(pkg).firstOrNull { it.id == id } ?: return
        val from = s.meta.updateFrom(s.source) ?: return
        updates[id] = UpdateState.CHECKING to ""
        scope.launch {
            val got = withContext(Dispatchers.IO) { runCatching { read(fetch(from)) } }
            val n = got.getOrNull()
            updates[id] = when {
                n == null -> UpdateState.FAILED to message(got.exceptionOrNull()!!).orEmpty()
                n.meta.key != s.meta.key -> UpdateState.FAILED to ctx.getString(R.string.us_error_not_same)
                !UserScripts.newer(n.meta.version, s.meta.version) && !(s.meta.version.isEmpty() && n.code != s.code) -> UpdateState.LATEST to ""
                else -> {
                    add(pkg, n.copy(source = s.source ?: n.source))
                    UpdateState.UPDATED to n.meta.version
                }
            }
        }
    }

    companion object {
        private val GREASY_PAGE = Regex("""^https://(greasyfork|sleazyfork)\.org/(?:[\w-]+/)?scripts/(\d+)(?:-[^/?#]*)?/?(?:[?#].*)?$""", RegexOption.IGNORE_CASE)

        /** A link to a user script, or to a script's page on Greasy Fork. */
        fun isScriptLink(url: String): Boolean {
            val u = Uri.parse(url)
            return u.scheme == "https" && (u.path.orEmpty().endsWith(".user.js", ignoreCase = true) || GREASY_PAGE.matches(url))
        }

        /** A Greasy Fork page → its code (the site's own "Install" address). */
        fun codeUrl(url: String): String =
            GREASY_PAGE.find(url)?.let { "https://${it.groupValues[1].lowercase()}.org/scripts/${it.groupValues[2]}/code/script.user.js" } ?: url

        private fun readMax(input: java.io.InputStream, max: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > max) throw IOException("too large")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    /** GET over https only (redirects too). @return the final address and the text. */
    private fun fetch(url: String): Pair<String, String> {
        if (!url.startsWith("https://", ignoreCase = true)) throw IOException(ctx.getString(R.string.us_error_https))
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", net.wzmn.wrappli.webmanifest.UserAgents.chromeLike(android.webkit.WebSettings.getDefaultUserAgent(ctx)))
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            if (!conn.url.protocol.equals("https", true)) throw IOException(ctx.getString(R.string.us_error_https))
            val bytes = try { conn.inputStream.use { readMax(it, UserScripts.MAX_CODE) } } catch (e: IOException) {
                if (e.message == "too large") throw TooBig() else throw e
            }
            return conn.url.toString() to bytes.decodeToString()
        } finally {
            conn.disconnect()
        }
    }
}
