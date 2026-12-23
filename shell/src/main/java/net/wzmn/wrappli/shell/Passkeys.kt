package net.wzmn.wrappli.shell

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.text.InputType
import android.text.TextUtils
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import net.wzmn.wrappli.webmanifest.LinkDomains
import net.wzmn.wrappli.webmanifest.PasskeyFile
import net.wzmn.wrappli.webmanifest.WebAuthn
import org.json.JSONArray
import org.json.JSONObject

/**
 * Passkeys kept by the app itself. The WebView offers sites none: Android lets only browsers it
 * knows speak for a site, and a password manager signs for any other app in that app's name,
 * which sites refuse (checked with KeePassDX, 2026-12-23).
 *
 * The page's `navigator.credentials` asks the app. Each passkey's private key is kept in the app's
 * private storage, encrypted ([PasskeyFile.seal]) with one key of the app's, itself encrypted by a key that never leaves
 * the phone's secure hardware and works once per fingerprint, face or screen lock ([unlock]). So they can be
 * exported under a password and restored (the owner's choice, 2026-12-23), and are useless copied off the phone. Which site is asking comes from the WebView (the sender's origin), never from the page,
 * and [WebAuthn.rpId] decides what it may use. Main page only, https only, one request at a time.
 * Readable without unlocking: only each one's id, site and account name.
 */
object Passkeys {
    private const val TAG = "Wrappli"
    private const val PREFS = "passkeys"
    /** The key in the phone's secure hardware that opens the app's own ([VAULT]). */
    private const val ALIAS = "passkeys"
    private const val VAULT = "vault"
    private const val B64 = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    private class Passkey(val id: String, val rpId: String, val userId: String, val userName: String, val created: Long, val sealed: String)

    private val main = Handler(Looper.getMainLooper())
    private var running: Request? = null

    /** An answer to the page: a result, or the error's name as browsers give it. */
    private class Request(val activity: Activity, val web: WebView, val number: Int, private val reply: (String) -> Unit) {
        val cancel = CancellationSignal()
        var dialog: AlertDialog? = null
        var done = false

        fun finish(o: JSONObject) {
            if (done) return
            done = true
            if (running === this) running = null
            dialog?.dismiss()
            reply(o.put("n", number).toString())
        }
        fun fail(name: String, why: String) {
            Log.i(TAG, "passkey: $name, $why")
            finish(JSONObject().put("error", name))
        }
        fun refused(why: String) = fail("NotAllowedError", why)
    }

    fun install(w: WebView, activity: Activity, config: ShellConfig) {
        if (!config.passkeys || !available(activity)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching {
            WebViewCompat.addWebMessageListener(w, "wrappliPasskeys", setOf("*")) { view, message, source, isMainFrame, proxy ->
                val m = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull() ?: return@addWebMessageListener
                val number = m.optInt("n")
                if (m.optString("kind") == "abort") {
                    running?.takeIf { it.number == number && it.web === view }?.let { it.cancel.cancel(); it.fail("AbortError", "the page stopped it") }
                    return@addWebMessageListener
                }
                val r = Request(activity, view, number) { text -> runCatching { proxy.postMessage(text) } }
                val origin = source.toString()
                // Its screen is gone, and with it the question.
                if (running?.activity?.isDestroyed == true) running = null
                when {
                    !isMainFrame -> r.refused("asked from a frame")
                    running != null -> r.refused("another request is open")
                    activity.isFinishing || AppLock.isCovered(activity) || !view.isShown -> r.refused("the page is not in front")
                    else -> { running = r; runCatching { start(r, view, origin, m) }.onFailure { r.refused(it.toString()) } }
                }
            }
            WebViewCompat.addDocumentStartJavaScript(w, SCRIPT, setOf("*"))
        }.onFailure { Log.w(TAG, "passkeys: $it") }
    }

    /** Without a screen lock on the phone there is nothing to guard a passkey with. */
    private fun available(c: Context) = c.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    private fun start(r: Request, web: WebView, origin: String, m: JSONObject) {
        val rpId = WebAuthn.rpId(origin, m.optString("rpId")) ?: return r.fail("SecurityError", "$origin asked for ${m.optString("rpId")}")
        val creating = m.getString("kind") == "create"
        val clientData = WebAuthn.clientData(creating, m.getString("challenge"), origin)
        val listed = m.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty().toSet()
        // The page may have been left while the question was open.
        fun stillThere() = Uri.parse(web.url.orEmpty()).let { "${it.scheme}://${it.encodedAuthority}" } == origin
        if (creating) create(r, rpId, m, listed, clientData, ::stillThere) else signIn(r, rpId, listed, clientData, ::stillThere)
    }

    // ---- A new passkey ----

    private fun create(r: Request, rpId: String, m: JSONObject, exclude: Set<String>, clientData: ByteArray, stillThere: () -> Boolean) {
        val algs = m.optJSONArray("algs")
        if (algs != null && algs.length() > 0 && (0 until algs.length()).none { algs.optInt(it) == WebAuthn.ES256 }) return r.fail("NotSupportedError", "no ES256")
        // The site wants a separate security key, not this phone.
        if (m.optString("attachment") == "cross-platform") return r.refused("asks for a security key")
        val userId = m.getString("userId")
        require(Base64.decode(userId, B64).size in 1..64)
        val userName = m.optString("userName").ifEmpty { m.optString("displayName") }.filterNot { it.isISOControl() }.take(100)
        val a = r.activity
        r.dialog = ChoiceDialog.show(
            a, R.string.pk_create_title, a.getString(R.string.pk_create_text, "<b>${TextUtils.htmlEncode(rpId)}</b>", "<b>${TextUtils.htmlEncode(userName)}</b>"),
            listOf(
                ChoiceDialog.Choice(R.string.pk_create) {
                    r.dialog = null
                    unlock(a, a.getString(R.string.pk_create_title), "$rpId · $userName", r.cancel, { r.refused(it) }) { opened ->
                        if (r.done) return@unlock
                        if (!stillThere()) return@unlock r.refused("the page was left")
                        if (list(a).any { it.id in exclude && it.rpId == rpId }) {
                            say(a, a.getString(R.string.pk_exists, rpId))
                            return@unlock r.fail("InvalidStateError", "already has one")
                        }
                        val idBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
                        val id = b64(idBytes)
                        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
                        val key = pair.public as ECPublicKey
                        val e = PasskeyFile.Entry(id, rpId, userId, userName, System.currentTimeMillis(), pair.private.encoded)
                        if (!save(a, list(a) + kept(e, opened))) return@unlock r.fail("UnknownError", "could not be saved")
                        val auth = WebAuthn.authenticatorData(rpId, idBytes, key)
                        Log.i(TAG, "passkey: created for $rpId")
                        r.finish(answer(id, clientData, auth).apply {
                            put("attestationObject", b64(WebAuthn.attestationObject(auth)))
                            put("publicKey", b64(key.encoded))
                        })
                    }
                },
                ChoiceDialog.Choice(R.string.pk_not_now) { r.refused("the user said no") },
            ),
        ) { r.refused("closed") }
    }

    // ---- Signing in ----

    private fun signIn(r: Request, rpId: String, allowed: Set<String>, clientData: ByteArray, stillThere: () -> Boolean) {
        val a = r.activity
        val mine = list(a).filter { it.rpId == rpId && (allowed.isEmpty() || it.id in allowed) }.sortedByDescending { it.created }
        when (mine.size) {
            0 -> { say(a, a.getString(R.string.pk_none, rpId)); r.refused("none for $rpId") }
            1 -> sign(r, mine[0], clientData, stillThere)
            else -> r.dialog = AlertDialog.Builder(a).setTitle(a.getString(R.string.pk_sign_in, rpId))
                .setItems(mine.map { it.userName.ifEmpty { it.rpId } }.toTypedArray()) { _, i -> r.dialog = null; sign(r, mine[i], clientData, stillThere) }
                .setOnCancelListener { r.refused("closed") }
                .show()
        }
    }

    private fun sign(r: Request, p: Passkey, clientData: ByteArray, stillThere: () -> Boolean) {
        val a = r.activity
        unlock(a, a.getString(R.string.pk_sign_in, p.rpId), p.userName, r.cancel, { r.refused(it) }) { opened ->
            if (r.done) return@unlock
            if (!stillThere()) return@unlock r.refused("the page was left")
            val auth = WebAuthn.authenticatorData(p.rpId)
            val signed = Signature.getInstance("SHA256withECDSA").run { initSign(PasskeyFile.privateKey(entry(p, opened).key)); update(WebAuthn.signed(auth, clientData)); sign() }
            Log.i(TAG, "passkey: signed in to ${p.rpId}")
            r.finish(answer(p.id, clientData, auth).put("signature", b64(signed)).put("userHandle", p.userId))
        }
    }

    private fun answer(id: String, clientData: ByteArray, auth: ByteArray) =
        JSONObject().put("id", id).put("clientDataJSON", b64(clientData)).put("authenticatorData", b64(auth))

    // ---- Unlocking ----

    /**
     * Android's own fingerprint / face / screen lock question, then [then] with the key that opens the
     * passkeys (wiped after it). [failed] when it was not answered, or [then] could not end.
     */
    private fun unlock(a: Activity, title: String, text: String?, cancel: CancellationSignal, failed: (String) -> Unit, then: (ByteArray) -> Unit) {
        val vault = prefs(a).getString(VAULT, null)?.let { Base64.decode(it, B64) }
        // Android 11+: the hardware's key works once, for this very answer. Android 10: in the few seconds after it.
        val once = Build.VERSION.SDK_INT >= 30
        fun cipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            if (vault == null) init(Cipher.ENCRYPT_MODE, hardwareKey(a))
            else init(Cipher.DECRYPT_MODE, keys().getKey(ALIAS, null) as? SecretKey ?: throw KeyPermanentlyInvalidatedException(), GCMParameterSpec(128, vault, 0, 12))
        }
        fun use(c: Cipher) {
            val opened = if (vault != null) c.doFinal(vault, 12, vault.size - 12) else ByteArray(32).also { SecureRandom().nextBytes(it) }
            try {
                if (vault == null) check(prefs(a).edit().putString(VAULT, b64(c.iv + c.doFinal(opened))).commit()) { "could not be saved" }
                then(opened)
            } finally { opened.fill(0) }
        }
        fun lost() {
            // Android drops such keys when the phone's screen lock is turned off: what they closed is gone.
            say(a, a.getString(R.string.pk_gone))
            prefs(a).edit().clear().commit()
            runCatching { keys().deleteEntry(ALIAS) }
            failed("the phone's key is gone")
        }
        val c = try { if (once) cipher() else null } catch (_: KeyPermanentlyInvalidatedException) { return lost() } catch (e: Exception) { return failed(e.toString()) }
        val b = BiometricPrompt.Builder(a).setTitle(title).setConfirmationRequired(false)
        if (!text.isNullOrEmpty()) b.setSubtitle(text)
        if (once) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        else @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
        // The PIN screen may hide the app for a moment: not leaving it (a locked app would lock again).
        AppLock.expectReturn()
        fun back() = main.postDelayed({ AppLock.expectReturn(false) }, 1000)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                back()
                try { use(c ?: cipher()) } catch (_: KeyPermanentlyInvalidatedException) { lost() } catch (e: Exception) { failed(e.toString()) }
            }
            override fun onAuthenticationError(code: Int, text: CharSequence) { back(); failed("not confirmed ($code)") }
        }
        if (c != null) b.build().authenticate(BiometricPrompt.CryptoObject(c), cancel, a.mainExecutor, callback)
        else b.build().authenticate(cancel, a.mainExecutor, callback)
    }

    /** A new one, in the phone's security chip where there is one, else in its ordinary secure hardware. */
    private fun hardwareKey(c: Context): SecretKey {
        fun make(chip: Boolean): SecretKey {
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
                .setUserAuthenticationRequired(true)
                .apply {
                    if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                    else @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(10)
                    if (chip) setIsStrongBoxBacked(true)
                }.build()
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
        }
        if (c.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) runCatching { return make(true) }
        return make(false)
    }

    // ---- What is kept ----

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** What a key is closed with: it opens only as this very passkey, on this very site. */
    private fun bound(id: String, rpId: String, userId: String) = "$id|$rpId|$userId".toByteArray()
    private fun kept(e: PasskeyFile.Entry, opened: ByteArray) = Passkey(e.id, e.rpId, e.userId, e.userName, e.created, b64(PasskeyFile.seal(opened, e.key, bound(e.id, e.rpId, e.userId))))
    private fun entry(p: Passkey, opened: ByteArray) =
        PasskeyFile.Entry(p.id, p.rpId, p.userId, p.userName, p.created, PasskeyFile.open(opened, Base64.decode(p.sealed, B64), bound(p.id, p.rpId, p.userId)))

    private fun list(c: Context): List<Passkey> {
        val a = JSONArray(prefs(c).getString("list", null) ?: return emptyList())
        return (0 until a.length()).map { a.getJSONObject(it) }
            .map { Passkey(it.getString("id"), it.getString("rpId"), it.getString("userId"), it.optString("userName"), it.optLong("created"), it.getString("key")) }
    }

    private fun save(c: Context, all: List<Passkey>): Boolean = prefs(c).edit().putString("list", JSONArray(all.map {
        JSONObject().put("id", it.id).put("rpId", it.rpId).put("userId", it.userId).put("userName", it.userName).put("created", it.created).put("key", it.sealed)
    }).toString()).commit()

    // ---- The list, export and import ----

    /** The menu's "Passkeys": each one's site and account (a tap: export it for KeePassXC, delete it), and all of them out and in. */
    fun manage(a: Activity) {
        val all = list(a).sortedWith(compareBy({ it.rpId }, { it.userName }))
        val b = AlertDialog.Builder(a).setTitle(R.string.pk_title).setNegativeButton(R.string.close, null)
            .setNeutralButton(R.string.pk_import) { _, _ -> pick(a, REQUEST_IMPORT, Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")) }
        if (all.isEmpty()) b.setMessage(R.string.pk_empty)
        else b.setPositiveButton(R.string.pk_export) { _, _ -> exportAll(a) }
            .setItems(all.map { "${it.rpId}\n${it.userName}" }.toTypedArray()) { _, i -> one(a, all[i]) }
        b.show()
    }

    private fun one(a: Activity, p: Passkey) {
        val what = arrayOf(a.getString(R.string.pk_keepass), a.getString(R.string.pk_delete))
        AlertDialog.Builder(a).setTitle(listOf(p.rpId, p.userName).filter { it.isNotEmpty() }.joinToString(" · "))
            .setItems(what) { _, i -> if (i == 0) exportForKeePass(a, p) else askDelete(a, p) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> manage(a) }
            .show()
    }

    private fun askDelete(a: Activity, p: Passkey) {
        AlertDialog.Builder(a).setTitle(R.string.pk_delete_title)
            .setMessage(a.getString(R.string.pk_delete_text, p.rpId, p.userName))
            .setPositiveButton(R.string.pk_delete) { _, _ -> save(a, list(a).filter { it.id != p.id }); manage(a) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> manage(a) }
            .show()
    }

    const val REQUEST_EXPORT = 44
    const val REQUEST_IMPORT = 45

    /** What the file being chosen will hold: already encrypted, or for KeePassXC. Kept only until then. */
    private var toWrite: ByteArray? = null

    @Suppress("DEPRECATION")
    private fun pick(a: Activity, request: Int, i: Intent) {
        AppLock.expectReturn()
        try { a.startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE), request) } catch (_: ActivityNotFoundException) { AppLock.expectReturn(false); toWrite = null; say(a, a.getString(R.string.pk_failed)) }
    }

    private fun unlockForFile(a: Activity, then: (ByteArray) -> Unit) =
        unlock(a, a.getString(R.string.pk_title), null, CancellationSignal(), { Log.i(TAG, "passkey file: $it") }, then)

    private fun exportAll(a: Activity) = askPassword(a, R.string.pk_export_title, R.string.pk_export_help, twice = true) { password ->
        unlockForFile(a) { opened ->
            val entries = list(a).map { entry(it, opened) }
            inBackground(a, { PasskeyFile.write(entries, password) }) { result ->
                password.fill(' ')
                toWrite = result.getOrNull() ?: return@inBackground say(a, a.getString(R.string.pk_failed))
                pick(a, REQUEST_EXPORT, Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "${ShellConfig.load(a).name}.wrappli-passkeys"))
            }
        }
    }

    private fun exportForKeePass(a: Activity, p: Passkey) {
        AlertDialog.Builder(a).setTitle(R.string.pk_keepass).setMessage(a.getString(R.string.pk_keepass_text, p.rpId))
            .setPositiveButton(R.string.pk_continue) { _, _ ->
                unlockForFile(a) { opened ->
                    toWrite = PasskeyFile.forKeePass(entry(p, opened))
                    pick(a, REQUEST_EXPORT, Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "${p.rpId}.passkey"))
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** From the activity: the file was chosen (or not). True when it was ours. */
    fun onActivityResult(a: Activity, request: Int, uri: Uri?): Boolean {
        if (request == REQUEST_EXPORT) {
            val bytes = toWrite
            toWrite = null
            if (uri != null) inBackground(a, { a.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes!!) } }) {
                say(a, a.getString(if (it.isSuccess) R.string.pk_exported else R.string.pk_failed))
            }
            return true
        }
        if (request != REQUEST_IMPORT) return false
        if (uri != null) inBackground(a, { a.contentResolver.openInputStream(uri)!!.use { LinkDomains.readAtMost(it, PasskeyFile.MAX_SIZE + 1) } }) { read ->
            val bytes = read.getOrNull() ?: return@inBackground say(a, a.getString(R.string.pk_failed))
            if (!PasskeyFile.isPasskeys(bytes)) return@inBackground say(a, a.getString(R.string.pk_bad_file))
            askPassword(a, R.string.pk_import_title, R.string.pk_import_help, twice = false) { password -> import(a, bytes, password) }
        }
        return true
    }

    private fun import(a: Activity, bytes: ByteArray, password: CharArray) = inBackground(a, { PasskeyFile.read(bytes, password) }) { result ->
        password.fill(' ')
        val entries = result.getOrElse { return@inBackground say(a, a.getString(if (it is PasskeyFile.WrongPassword) R.string.pk_wrong_password else R.string.pk_bad_file)) }
        unlockForFile(a) { opened ->
            val have = list(a)
            val new = entries.distinctBy { it.id }.filter { e -> have.none { it.id == e.id } }
            val saved = save(a, have + new.map { kept(it, opened) })
            say(a, if (saved) a.getString(R.string.pk_imported, new.size) else a.getString(R.string.pk_failed))
            if (saved) manage(a)
        }
    }

    private fun askPassword(a: Activity, title: Int, help: Int, twice: Boolean, then: (CharArray) -> Unit) {
        val density = a.resources.displayMetrics.density
        fun field(hint: Int) = EditText(a).apply {
            setHint(hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val first = field(R.string.pk_password)
        val again = if (twice) field(R.string.pk_password_again) else null
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * density).toInt(), (8 * density).toInt(), (24 * density).toInt(), 0)
            addView(TextView(a).apply {
                setText(help)
                a.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary)).let { t -> try { t.getColorStateList(0) } finally { t.recycle() } }?.let(::setTextColor)
                setPadding(0, 0, 0, (12 * density).toInt())
            })
            addView(first)
            again?.let(::addView)
        }
        val d = AlertDialog.Builder(a).setTitle(title).setView(box).setPositiveButton(R.string.pk_continue, null).setNegativeButton(android.R.string.cancel, null).create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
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
            r.exceptionOrNull()?.let { Log.w(TAG, "passkey file: ${it.javaClass.simpleName}") }
            main.post { if (!a.isDestroyed) then(r) }
        }.start()
    }

    private fun say(a: Activity, text: String) = Toast.makeText(a, text, Toast.LENGTH_LONG).show()
    private fun b64(b: ByteArray): String = Base64.encodeToString(b, B64)

    /** The page's side: `navigator.credentials` for passkeys, everything else as it was. */
    private val SCRIPT = """
        (function(){
          var port = window.wrappliPasskeys, c = navigator.credentials;
          if (window.top !== window || location.protocol !== 'https:' || !port || !c || window.__wrappliPasskeys) return;
          Object.defineProperty(window, '__wrappliPasskeys', { value: true });
          var seq = 0, waiting = {};
          port.onmessage = function(e){
            var m = JSON.parse(e.data), w = waiting[m.n]; if (!w) return; delete waiting[m.n];
            if (m.error) w.no(new DOMException('The operation either timed out or was not allowed.', m.error)); else w.ok(m);
          };
          function bytes(v){ return v instanceof ArrayBuffer ? new Uint8Array(v) : new Uint8Array(v.buffer, v.byteOffset, v.byteLength); }
          function to(v){ var b = bytes(v), s = ''; for (var i = 0; i < b.length; i++) s += String.fromCharCode(b[i]);
            return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, ''); }
          function from(s){ var t = atob(s.replace(/-/g, '+').replace(/_/g, '/')), b = new Uint8Array(t.length);
            for (var i = 0; i < t.length; i++) b[i] = t.charCodeAt(i); return b.buffer; }
          function ask(m, signal){ return new Promise(function(ok, no){
            if (signal && signal.aborted) return no(signal.reason);
            m.n = ++seq; waiting[m.n] = { ok: ok, no: no };
            if (signal) signal.addEventListener('abort', function(){ if (!waiting[m.n]) return; delete waiting[m.n];
              port.postMessage(JSON.stringify({ kind: 'abort', n: m.n })); no(signal.reason); });
            port.postMessage(JSON.stringify(m)); }); }
          function type(name, parent){
            if (window[name]) return window[name];
            var f = function(){ throw new TypeError('Illegal constructor'); };
            Object.defineProperty(f, 'name', { value: name });
            if (parent) { f.prototype = Object.create(parent.prototype); Object.defineProperty(f.prototype, 'constructor', { value: f, configurable: true, writable: true }); }
            Object.defineProperty(f.prototype, Symbol.toStringTag, { value: name, configurable: true });
            Object.defineProperty(window, name, { value: f, configurable: true, writable: true });
            return f; }
          var Cred = type('PublicKeyCredential', window.Credential), Resp = type('AuthenticatorResponse'),
              Made = type('AuthenticatorAttestationResponse', Resp), Signed = type('AuthenticatorAssertionResponse', Resp);
          function make(f, fields){ var o = Object.create(f.prototype);
            for (var k in fields) Object.defineProperty(o, k, { value: fields[k], enumerable: typeof fields[k] !== 'function' }); return o; }
          function credential(m, extensions){
            var made = !!m.attestationObject, json = { clientDataJSON: m.clientDataJSON, authenticatorData: m.authenticatorData }, r;
            if (made) {
              json.attestationObject = m.attestationObject; json.publicKey = m.publicKey; json.publicKeyAlgorithm = -7; json.transports = ['internal'];
              r = make(Made, { clientDataJSON: from(m.clientDataJSON), attestationObject: from(m.attestationObject), getTransports: function(){ return ['internal']; },
                getAuthenticatorData: function(){ return from(m.authenticatorData); }, getPublicKey: function(){ return from(m.publicKey); }, getPublicKeyAlgorithm: function(){ return -7; } });
            } else {
              json.signature = m.signature; json.userHandle = m.userHandle;
              r = make(Signed, { clientDataJSON: from(m.clientDataJSON), authenticatorData: from(m.authenticatorData), signature: from(m.signature), userHandle: from(m.userHandle) });
            }
            return make(Cred, { id: m.id, rawId: from(m.id), type: 'public-key', authenticatorAttachment: 'platform', response: r,
              getClientExtensionResults: function(){ return extensions; },
              toJSON: function(){ return { id: m.id, rawId: m.id, type: 'public-key', authenticatorAttachment: 'platform', response: json, clientExtensionResults: extensions }; } });
          }
          function ids(l){ return (l || []).map(function(x){ return to(x.id); }); }
          var create = c.create, get = c.get;
          function put(name, f){ Object.defineProperty(c, name, { value: f, configurable: true, writable: true }); }
          put('create', function(o){
            var p = o && o.publicKey; if (!p) return create.apply(c, arguments);
            return Promise.resolve().then(function(){
              if (!p.rp || !p.user || !p.pubKeyCredParams) throw new TypeError('publicKey: a member is missing');
              return ask({ kind: 'create', challenge: to(p.challenge), rpId: p.rp.id || '', userId: to(p.user.id), userName: String(p.user.name || ''), displayName: String(p.user.displayName || ''),
                algs: p.pubKeyCredParams.map(function(x){ return x.alg; }), ids: ids(p.excludeCredentials),
                attachment: (p.authenticatorSelection || {}).authenticatorAttachment || '' }, o.signal);
            }).then(function(m){ return credential(m, p.extensions && p.extensions.credProps ? { credProps: { rk: true } } : {}); });
          });
          put('get', function(o){
            var p = o && o.publicKey; if (!p) return get.apply(c, arguments);
            // Offered quietly in the site's name field: not here (and said so below). It waits, as in a browser without a passkey.
            if (o.mediation === 'conditional') return new Promise(function(ok, no){ var s = o.signal;
              if (s) { if (s.aborted) no(s.reason); else s.addEventListener('abort', function(){ no(s.reason); }); } });
            return Promise.resolve().then(function(){
              return ask({ kind: 'get', challenge: to(p.challenge), rpId: p.rpId || '', ids: ids(p.allowCredentials) }, o.signal);
            }).then(function(m){ return credential(m, {}); });
          });
          Cred.isUserVerifyingPlatformAuthenticatorAvailable = function(){ return Promise.resolve(true); };
          Cred.isConditionalMediationAvailable = function(){ return Promise.resolve(false); };
        })();
    """.trimIndent()
}
