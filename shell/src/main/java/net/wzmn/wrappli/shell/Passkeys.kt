package net.wzmn.wrappli.shell

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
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
import android.text.TextUtils
import android.util.Base64
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.wzmn.wrappli.webmanifest.WebAuthn
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * Passkeys kept by the app itself. The WebView offers sites none: Android lets only browsers it
 * knows speak for a site, and a password manager signs for any other app in that app's name,
 * which sites refuse (checked with KeePassDX, 2026-12-23).
 *
 * The page's `navigator.credentials` asks the app. Each passkey is a key pair made in the phone's
 * secure hardware (never readable, by the app either); every use needs the phone's fingerprint, face or
 * screen lock. Which site is asking comes from the WebView (the sender's origin), never from the page,
 * and [WebAuthn.rpId] decides what it may use. Main page only, https only, one request at a time.
 * What is stored beside the key is only its id, site and account name.
 */
object Passkeys {
    private const val TAG = "Wrappli"
    private const val PREFS = "passkeys"
    private const val ALIAS = "passkey:"
    private const val B64 = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    class Passkey(val id: String, val rpId: String, val userId: String, val userName: String, val created: Long)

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
                    confirm(r, a.getString(R.string.pk_create_title), "$rpId · $userName", null) {
                        if (!stillThere()) return@confirm r.refused("the page was left")
                        if (list(a).any { it.id in exclude && it.rpId == rpId }) {
                            say(a, a.getString(R.string.pk_exists, rpId))
                            return@confirm r.fail("InvalidStateError", "already has one")
                        }
                        val idBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
                        val id = Base64.encodeToString(idBytes, B64)
                        val key = newKey(a, ALIAS + id)
                        if (!save(a, list(a) + Passkey(id, rpId, userId, userName, System.currentTimeMillis()))) {
                            keys().deleteEntry(ALIAS + id)
                            return@confirm r.fail("UnknownError", "could not be saved")
                        }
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

    /** In the phone's security chip where there is one, else in its ordinary secure hardware. */
    private fun newKey(c: Context, alias: String): ECPublicKey {
        fun make(chip: Boolean): ECPublicKey {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true)
                .apply {
                    if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                    // Android 10 cannot tie one use to the screen lock: the few seconds after it.
                    else @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(10)
                    if (chip) setIsStrongBoxBacked(true)
                }.build()
            return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair().public as ECPublicKey
        }
        if (c.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_STRONGBOX_KEYSTORE)) runCatching { return make(true) }
        return make(false)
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
        val signature = Signature.getInstance("SHA256withECDSA")
        fun ready() = signature.initSign(keys().getKey(ALIAS + p.id, null) as? PrivateKey ?: throw KeyPermanentlyInvalidatedException())
        // Android 11+: the key signs once, for this very fingerprint. Android 10: after it.
        if (Build.VERSION.SDK_INT >= 30) try { ready() } catch (_: KeyPermanentlyInvalidatedException) {
            // Android drops such keys when the phone's screen lock is turned off.
            say(a, a.getString(R.string.pk_gone, p.rpId))
            delete(a, p)
            return r.refused("the key is gone")
        }
        confirm(r, a.getString(R.string.pk_sign_in, p.rpId), p.userName, signature.takeIf { Build.VERSION.SDK_INT >= 30 }) {
            if (!stillThere()) return@confirm r.refused("the page was left")
            if (Build.VERSION.SDK_INT < 30) ready()
            val auth = WebAuthn.authenticatorData(p.rpId)
            signature.update(WebAuthn.signed(auth, clientData))
            val signed = signature.sign()
            Log.i(TAG, "passkey: signed in to ${p.rpId}")
            r.finish(answer(p.id, clientData, auth).put("signature", b64(signed)).put("userHandle", p.userId))
        }
    }

    private fun answer(id: String, clientData: ByteArray, auth: ByteArray) =
        JSONObject().put("id", id).put("clientDataJSON", b64(clientData)).put("authenticatorData", b64(auth))

    /** Android's own fingerprint / face / screen lock question; [signature] is opened by the answer. */
    private fun confirm(r: Request, title: String, text: String, signature: Signature?, then: () -> Unit) {
        val a = r.activity
        val b = BiometricPrompt.Builder(a).setTitle(title).setSubtitle(text).setConfirmationRequired(false)
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        else @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
        // The PIN screen may hide the app for a moment: not leaving it (a locked app would lock again).
        AppLock.expectReturn()
        fun back() = main.postDelayed({ AppLock.expectReturn(false) }, 1000)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                back()
                if (!r.done) runCatching(then).onFailure { r.fail("UnknownError", it.toString()) }
            }
            override fun onAuthenticationError(code: Int, text: CharSequence) { back(); r.refused("not confirmed ($code)") }
        }
        if (signature != null) b.build().authenticate(BiometricPrompt.CryptoObject(signature), r.cancel, a.mainExecutor, callback)
        else b.build().authenticate(r.cancel, a.mainExecutor, callback)
    }

    // ---- What is kept ----

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun list(c: Context): List<Passkey> {
        val a = JSONArray(prefs(c).getString("list", null) ?: return emptyList())
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Passkey(it.getString("id"), it.getString("rpId"), it.getString("userId"), it.optString("userName"), it.optLong("created")) }
    }

    private fun save(c: Context, all: List<Passkey>): Boolean = prefs(c).edit().putString("list", JSONArray(all.map {
        JSONObject().put("id", it.id).put("rpId", it.rpId).put("userId", it.userId).put("userName", it.userName).put("created", it.created)
    }).toString()).commit()

    private fun delete(c: Context, p: Passkey) {
        save(c, list(c).filter { it.id != p.id })
        runCatching { keys().deleteEntry(ALIAS + p.id) }
    }

    /** The menu's "Passkeys": each one's site and account; a tap offers to delete it. */
    fun manage(a: Activity) {
        val all = list(a).sortedWith(compareBy({ it.rpId }, { it.userName }))
        val b = AlertDialog.Builder(a).setTitle(R.string.pk_title).setNegativeButton(R.string.close, null)
        if (all.isEmpty()) b.setMessage(R.string.pk_empty)
        else b.setItems(all.map { "${it.rpId}\n${it.userName}" }.toTypedArray()) { _, i ->
            val p = all[i]
            AlertDialog.Builder(a).setTitle(R.string.pk_delete_title)
                .setMessage(a.getString(R.string.pk_delete_text, p.rpId, p.userName))
                .setPositiveButton(R.string.pk_delete) { _, _ -> delete(a, p); manage(a) }
                .setNegativeButton(android.R.string.cancel) { _, _ -> manage(a) }
                .show()
        }
        b.show()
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
