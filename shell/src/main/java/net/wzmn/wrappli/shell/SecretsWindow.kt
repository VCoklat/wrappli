package net.wzmn.wrappli.shell

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import net.wzmn.wrappli.shell.Secrets.say
import net.wzmn.wrappli.webmanifest.LinkDomains
import net.wzmn.wrappli.webmanifest.SecretsFile

/**
 * "Passwords and passkeys": the list of what the app keeps for its sites, opened with one unlock; show, copy,
 * change and delete; export all to a file under a password, and import. Its windows cannot be photographed, and
 * all close (the opened key wiped) when the app is left, so nothing of them stays over the app's lock.
 */
object SecretsWindow {
    const val ACTION = "net.wzmn.wrappli.shell.action.SECRETS"
    private const val REQUEST_EXPORT = 44
    private const val REQUEST_IMPORT = 45

    private val main = Handler(Looper.getMainLooper())
    private val windows = mutableSetOf<Dialog>()
    /** How many times the app was left: a file made ready meanwhile is dropped. */
    private var left = 0

    /** A window of ours, closed with the others when the app is left. */
    fun track(d: Dialog) { windows.removeAll { !it.isShowing }; windows += d }
    fun onLeft(a: Activity) { left++; windows.toList().forEach { d -> runCatching { if (d.isShowing) d.dismiss() } }; windows.clear() }

    private fun AlertDialog.Builder.open(secret: Boolean = false): AlertDialog = create().also { d ->
        if (secret) d.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        d.show()
        track(d)
    }

    fun show(a: Activity) {
        if (!Secrets.available(a)) { say(a, a.getString(R.string.sec_no_lock)); return }
        if (Secrets.passwords(a).isEmpty() && Secrets.passkeys(a).isEmpty()) list(a, null)
        else unlock(a) { opened -> list(a, opened.copyOf()) }
    }

    private fun unlock(a: Activity, then: (ByteArray) -> Unit) =
        Secrets.unlock(a, a.getString(R.string.sec_title), null, CancellationSignal(), { byUser -> if (!byUser) say(a, a.getString(R.string.pk_failed)) }, then)

    private fun list(a: Activity, key: ByteArray?) {
        lateinit var d: AlertDialog
        val box = column(a)
        fun row(first: String, second: String, tap: () -> Unit) = box.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(a, 24), dp(a, 10), dp(a, 24), dp(a, 10))
            background = a.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).let { t -> try { t.getDrawable(0) } finally { t.recycle() } }
            isFocusable = true
            addView(label(a, first, 16f))
            if (second.isNotEmpty()) addView(label(a, second, 14f, dim = true))
            setOnClickListener { tap() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        fun head(text: Int) = box.addView(label(a, a.getString(text), 14f, dim = true).apply { setPaddingRelative(dp(a, 24), dp(a, 14), dp(a, 24), dp(a, 2)) })
        fun fill() {
            box.removeAllViews()
            val passwords = Secrets.passwords(a).sortedWith(compareBy({ Passwords.hostOf(it.origin) }, { it.user }))
            val passkeys = Secrets.passkeys(a).sortedWith(compareBy({ it.rpId }, { it.userName }))
            val never = Secrets.never(a).sorted()
            if (passwords.isEmpty() && passkeys.isEmpty()) box.addView(label(a, a.getString(R.string.sec_empty), 16f).apply { setPaddingRelative(dp(a, 24), dp(a, 12), dp(a, 24), dp(a, 12)) })
            if (key != null && passwords.isNotEmpty()) { head(R.string.pw_title); for (p in passwords) row(Passwords.hostOf(p.origin), p.user) { password(a, p, key, ::fill) } }
            if (key != null && passkeys.isNotEmpty()) { head(R.string.pk_title); for (p in passkeys) row(p.rpId, p.userName) { passkey(a, p, key, ::fill) } }
            if (never.isNotEmpty()) { head(R.string.pw_never_for); for (o in never) row(Passwords.hostOf(o), "") { again(a, o, ::fill) } }
        }
        fill()
        d = AlertDialog.Builder(a).setTitle(R.string.sec_title).setView(ScrollView(a).apply { addView(box) })
            .setNegativeButton(R.string.close, null)
            .setNeutralButton(R.string.pk_import) { _, _ -> pick(a, REQUEST_IMPORT, Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")) }
            .apply { if (key != null) setPositiveButton(R.string.pk_export, null) }
            .setOnDismissListener { key?.fill(0) }
            .open(secret = true)
        // By hand: the list (and its opened key) stays until the file is made.
        if (key != null) d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { export(a, key) }
    }

    // ---- One entry ----

    private fun password(a: Activity, p: Secrets.Password, key: ByteArray, changed: () -> Unit) {
        fun open(): SecretsFile.Password? = runCatching { Secrets.open(p, key) }.getOrElse { say(a, a.getString(R.string.pk_failed)); null }
        val what = listOf(R.string.pw_show, R.string.pw_copy, R.string.pw_edit, R.string.pk_delete)
        AlertDialog.Builder(a).setTitle(listOf(Passwords.hostOf(p.origin), p.user).filter { it.isNotEmpty() }.joinToString(" · "))
            .setItems(what.map { a.getString(it) }.toTypedArray()) { _, i ->
                when (what[i]) {
                    R.string.pw_show -> open()?.let { e ->
                        val text = label(a, e.password, 20f).apply {
                            typeface = android.graphics.Typeface.MONOSPACE
                            textDirection = View.TEXT_DIRECTION_LTR
                            setPaddingRelative(dp(a, 24), dp(a, 16), dp(a, 24), dp(a, 8))
                        }
                        AlertDialog.Builder(a).setTitle(p.user.ifEmpty { Passwords.hostOf(p.origin) }).setView(ScrollView(a).apply { addView(text) }).setPositiveButton(R.string.close, null).open(secret = true)
                    }
                    R.string.pw_copy -> open()?.let { e ->
                        val clip = ClipData.newPlainText("", e.password)
                        // Not shown in the preview, nor kept by keyboards that respect it.
                        clip.description.extras = PersistableBundle().apply { putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
                        a.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                        if (Build.VERSION.SDK_INT < 33) say(a, a.getString(R.string.pw_copied))
                    }
                    R.string.pw_edit -> open()?.let { edit(a, p, it, key, changed) }
                    else -> delete(a, R.string.pw_delete_title, a.getString(R.string.pw_delete_text, Passwords.hostOf(p.origin), p.user)) {
                        Secrets.savePasswords(a, Secrets.passwords(a).filterNot { it.origin == p.origin && it.user == p.user }); changed()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null).open(secret = true)
    }

    private fun edit(a: Activity, p: Secrets.Password, e: SecretsFile.Password, key: ByteArray, changed: () -> Unit) {
        val user = field(a, R.string.pw_user, secret = false).apply { setText(e.user) }
        val password = field(a, R.string.pk_password, secret = false).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD; setText(e.password) }
        val d = AlertDialog.Builder(a).setTitle(Passwords.hostOf(p.origin)).setView(form(a, null, user, password)).setPositiveButton(R.string.pw_save, null).setNegativeButton(R.string.cancel, null).open(secret = true)
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (password.length() == 0) return@setOnClickListener
            val name = user.text.toString().trim()
            if (name != p.user && Secrets.passwords(a).any { it.origin == p.origin && it.user == name }) { user.error = a.getString(R.string.pw_name_taken); return@setOnClickListener }
            val new = runCatching { Secrets.close(SecretsFile.Password(e.origin, name, password.text.toString(), System.currentTimeMillis()), key) }.getOrNull()
            val ok = new != null && Secrets.savePasswords(a, Secrets.merged(Secrets.passwords(a).filterNot { it.origin == p.origin && it.user == p.user }, listOf(new)))
            if (ok) { d.dismiss(); changed() } else say(a, a.getString(R.string.pk_failed))
        }
    }

    private fun passkey(a: Activity, p: Secrets.Passkey, key: ByteArray, changed: () -> Unit) {
        AlertDialog.Builder(a).setTitle(listOf(p.rpId, p.userName).filter { it.isNotEmpty() }.joinToString(" · "))
            .setItems(arrayOf(a.getString(R.string.pk_keepass), a.getString(R.string.pk_delete))) { _, i ->
                if (i == 0) forKeePass(a, p, key)
                else delete(a, R.string.pk_delete_title, a.getString(R.string.pk_delete_text, p.rpId, p.userName)) { Secrets.savePasskeys(a, Secrets.passkeys(a).filter { it.id != p.id }); changed() }
            }
            .setNegativeButton(R.string.cancel, null).open(secret = true)
    }

    private fun delete(a: Activity, title: Int, text: String, then: () -> Unit) {
        AlertDialog.Builder(a).setTitle(title).setMessage(text).setPositiveButton(R.string.pk_delete) { _, _ -> then() }.setNegativeButton(R.string.cancel, null).open()
    }

    private fun again(a: Activity, origin: String, changed: () -> Unit) {
        AlertDialog.Builder(a).setTitle(Passwords.hostOf(origin)).setMessage(R.string.pw_again_text)
            .setPositiveButton(R.string.pw_again) { _, _ -> Secrets.setNever(a, Secrets.never(a) - origin); changed() }.setNegativeButton(R.string.cancel, null).open()
    }

    // ---- Out to a file, and in ----

    /** What the file being chosen will hold: already encrypted, or for KeePassXC; and what to say then. Kept only until then. */
    private var toWrite: Pair<ByteArray, String>? = null

    @Suppress("DEPRECATION")
    private fun pick(a: Activity, request: Int, i: Intent) {
        Secrets.expectTrip()
        try { a.startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE), request) }
        catch (_: ActivityNotFoundException) { Secrets.tripOver(); toWrite = null; say(a, a.getString(R.string.pk_failed)); return }
        // It did not open after all: the app was not left, and the next time it is counts.
        main.postDelayed({ if (a.hasWindowFocus()) Secrets.tripOver() }, 3000)
    }

    private fun create(a: Activity, name: String) = pick(a, REQUEST_EXPORT, Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name))

    private fun export(a: Activity, key: ByteArray) = askPassword(a, R.string.pk_export_title, R.string.pk_export_help, twice = true) { password ->
        // One that cannot be read must not keep the others in.
        val passwords = Secrets.passwords(a).mapNotNull { runCatching { Secrets.open(it, key) }.getOrNull() }
        val passkeys = Secrets.passkeys(a).mapNotNull { runCatching { Secrets.open(it, key) }.getOrNull() }
        if (passwords.isEmpty() && passkeys.isEmpty()) return@askPassword say(a, a.getString(R.string.pk_failed))
        val lost = Secrets.passwords(a).size + Secrets.passkeys(a).size - passwords.size - passkeys.size
        val before = left
        inBackground(a, { SecretsFile.write(SecretsFile.Contents(passwords, passkeys), password) }) { result ->
            password.fill(' ')
            val bytes = result.getOrNull() ?: return@inBackground say(a, a.getString(R.string.pk_failed))
            if (left != before) return@inBackground
            toWrite = bytes to counted(a, R.string.pk_exported, passwords.size + passkeys.size, lost)
            create(a, "${ShellConfig.load(a).name}.wrappli-passwords")
        }
    }

    /** "Exported: 5", and what could not be read, if any. */
    private fun counted(a: Activity, text: Int, n: Int, lost: Int) = a.getString(text, n) + (if (lost > 0) "\n" + a.getString(R.string.pk_skipped, lost) else "")

    private fun forKeePass(a: Activity, p: Secrets.Passkey, key: ByteArray) {
        AlertDialog.Builder(a).setTitle(R.string.pk_keepass).setMessage(a.getString(R.string.pk_keepass_text, p.rpId))
            .setPositiveButton(R.string.pk_continue) { _, _ ->
                val bytes = runCatching { SecretsFile.forKeePass(Secrets.open(p, key)) }.getOrNull() ?: return@setPositiveButton say(a, a.getString(R.string.pk_failed))
                toWrite = bytes to a.getString(R.string.pk_exported, 1)
                create(a, "${p.rpId}.passkey")
            }
            .setNegativeButton(R.string.cancel, null).open()
    }

    /** From the activity: the file was chosen (or not). True when it was ours. */
    fun onActivityResult(a: Activity, request: Int, uri: Uri?): Boolean {
        if (request != REQUEST_EXPORT && request != REQUEST_IMPORT) return false
        Secrets.tripOver()
        if (request == REQUEST_EXPORT) {
            val what = toWrite
            toWrite = null
            if (uri == null) return true
            // Android ended the app meanwhile: nothing to write, and the file (perhaps an older copy) stays as it is.
            if (what == null) { say(a, a.getString(R.string.pk_failed)); return true }
            inBackground(a, { a.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(what.first) } }) { say(a, if (it.isSuccess) what.second else a.getString(R.string.pk_failed)) }
            return true
        }
        if (uri != null) inBackground(a, { a.contentResolver.openInputStream(uri)!!.use { LinkDomains.readAtMost(it, SecretsFile.MAX_SIZE + 1) } }) { read ->
            val bytes = read.getOrNull() ?: return@inBackground say(a, a.getString(R.string.pk_failed))
            if (!SecretsFile.isOurs(bytes)) return@inBackground say(a, a.getString(R.string.pk_bad_file))
            AppLock.whenOpen(a) { askPassword(a, R.string.pk_import_title, R.string.pk_import_help, twice = false) { password -> import(a, bytes, password) } }
        }
        return true
    }

    private fun import(a: Activity, bytes: ByteArray, password: CharArray) = inBackground(a, { SecretsFile.read(bytes, password) }) { result ->
        password.fill(' ')
        val all = result.getOrElse { return@inBackground say(a, a.getString(if (it is SecretsFile.WrongPassword) R.string.pk_wrong_password else R.string.pk_bad_file)) }
        unlock(a) { opened ->
            // What the app has stays: the file may be older.
            val passkeys = Secrets.passkeys(a)
            val newKeys = all.passkeys.distinctBy { it.id }.filter { e -> passkeys.none { it.id == e.id } }.map { Secrets.close(it, opened) }
            val passwords = Secrets.passwords(a)
            val newPasswords = all.passwords.distinctBy { it.origin to it.user }.filter { e -> passwords.none { it.origin == e.origin && it.user == e.user } }.map { Secrets.close(it, opened) }
            val ok = Secrets.savePasskeys(a, passkeys + newKeys) && Secrets.savePasswords(a, passwords + newPasswords)
            say(a, if (ok) counted(a, R.string.pk_imported, newKeys.size + newPasswords.size, all.skipped) else a.getString(R.string.pk_failed))
            if (ok) list(a, opened.copyOf())
        }
    }

    private fun askPassword(a: Activity, title: Int, help: Int, twice: Boolean, then: (CharArray) -> Unit) {
        val first = field(a, R.string.pk_password, secret = true)
        val again = if (twice) field(a, R.string.pk_password_again, secret = true) else null
        val d = AlertDialog.Builder(a).setTitle(title).setView(form(a, a.getString(help), *listOfNotNull(first, again).toTypedArray())).setPositiveButton(R.string.pk_continue, null).setNegativeButton(R.string.cancel, null).open(secret = true)
        first.requestFocus()
        // By hand: Android's own button would close the window on a password that is refused.
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            when {
                twice && first.length() < 8 -> first.error = a.getString(R.string.pk_password_short)
                again != null && again.text.toString() != first.text.toString() -> again.error = a.getString(R.string.pk_passwords_differ)
                first.length() == 0 -> Unit
                else -> { val p = CharArray(first.length()).also { TextUtils.getChars(first.text, 0, it.size, it, 0) }; d.dismiss(); then(p) }
            }
        }
    }

    private fun <T> inBackground(a: Activity, work: () -> T, then: (Result<T>) -> Unit) {
        Thread {
            val r = runCatching(work)
            r.exceptionOrNull()?.let { Log.w(Secrets.TAG, "secrets file: ${it.javaClass.simpleName}") }
            main.post { if (!a.isDestroyed) then(r) }
        }.start()
    }

    // ---- Pieces ----

    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()
    private fun column(a: Activity) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }

    private fun label(a: Activity, s: String, size: Float, dim: Boolean = false) = TextView(a).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        a.obtainStyledAttributes(intArrayOf(if (dim) android.R.attr.textColorSecondary else android.R.attr.textColorPrimary)).let { t -> try { t.getColorStateList(0) } finally { t.recycle() } }?.let(::setTextColor)
    }

    private fun field(a: Activity, hint: Int, secret: Boolean) = EditText(a).apply {
        setHint(hint)
        inputType = InputType.TYPE_CLASS_TEXT or (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    private fun form(a: Activity, help: String?, vararg fields: EditText) = ScrollView(a).apply {
        addView(column(a).apply {
            setPadding(dp(a, 24), dp(a, 8), dp(a, 24), 0)
            help?.let { addView(label(a, it, 14f).apply { setPadding(0, 0, 0, dp(a, 12)) }) }
            fields.forEach { addView(it) }
        })
    }
}
