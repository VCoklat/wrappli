package net.wzmn.wrappli.shell

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.graphics.Color
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.WeakHashMap

/**
 * App lock: when the user turned it on for this app, its screens open only after the phone's
 * fingerprint, face or screen lock (Android's own prompt, nothing of ours to remember).
 *
 * Process-wide: once unlocked, every screen of the app (new windows, reader view) is open until
 * the app has been left (no screen of it started) for [ShellConfig.appLockAfter] seconds. A trip
 * the app starts itself and waits for (the file picker) does not count as leaving. While locked,
 * each screen is covered by a plain view (the app's icon and name, an Unlock button) that takes
 * every touch; Back leaves the app. With the lock on, recent apps show no preview (Android 13+).
 * A phone without a screen lock cannot lock anything: the app opens as usual.
 */
object AppLock {
    private var installed = false
    private var started = 0
    private var leftAt = 0L
    private var unlocked = false
    private var unlockedAt = 0L
    private var ownTrip = false
    /** A trip of our own longer than this is a way out like any other. */
    private const val TRIP_MS = 5 * 60_000L
    /** The question on the screen now, if any: a late answer to an earlier one must not count as this one's end. */
    private var prompt: Any? = null
    /** A screen is being made again (changed settings, language): not a way out of the app and back. */
    private var remaking = false
    private val covers = WeakHashMap<Activity, View>()
    /** What each covered screen does once it is unlocked. */
    private val waiting = WeakHashMap<Activity, LinkedHashMap<String, () -> Unit>>()
    private val backCallbacks = WeakHashMap<Activity, Any>()

    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityStarted(a: Activity) {
                // Right after unlocking: the screen lock's PIN screen may have hidden the app for a moment.
                val justUnlocked = SystemClock.elapsedRealtime() - unlockedAt < 3_000
                if (started == 0 && unlocked && !(ownTrip && SystemClock.elapsedRealtime() - leftAt < TRIP_MS) && !justUnlocked && !remaking) {
                    val after = config(a)?.appLockAfter ?: 0
                    if (SystemClock.elapsedRealtime() - leftAt >= after * 1000L) unlocked = false
                }
                ownTrip = false
                remaking = false
                started++
            }
            override fun onActivityResumed(a: Activity) = check(a)
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) {
                started = (started - 1).coerceAtLeast(0)
                // Made again at once: its question stays on the screen, and opens the new one too.
                if (started == 0 && a.isChangingConfigurations) remaking = true
                else if (started == 0) {
                    leftAt = SystemClock.elapsedRealtime()
                    // A prompt open when the app was left is gone (its callback may never come).
                    prompt = null
                }
            }
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) { covers.remove(a); waiting.remove(a) }
        })
    }

    /** The app is about to start another app's screen and come back with its answer (file picker). */
    fun expectReturn(expect: Boolean = true) { ownTrip = expect }

    private fun config(a: Activity): ShellConfig? = runCatching { ShellConfig.load(a) }.getOrNull()

    /** On every screen shown: cover it if the app is locked, and ask to unlock. */
    fun check(a: Activity) {
        val on = config(a)?.appLock == true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) a.setRecentsScreenshotEnabled(!on)
        val secure = a.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
        if (!on || !secure) { unlocked = true; uncoverAll(); return }
        if (unlocked) { uncover(a); return }
        cover(a)
        if (refused) { refused = false; return }
        prompt(a)
    }

    private fun prompt(a: Activity) {
        if (prompt != null || a.isFinishing) return
        val name = config(a)?.name ?: a.title?.toString().orEmpty()
        if (Build.VERSION.SDK_INT < 29) { askScreenLock(a, name); return }
        val b = BiometricPrompt.Builder(a).setTitle(a.getString(R.string.lock_prompt_title, name))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
        }
        val mine = Any()
        prompt = mine
        try {
            b.build().authenticate(CancellationSignal(), a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    prompt = null
                    unlocked = true
                    unlockedAt = SystemClock.elapsedRealtime()
                    uncoverAll()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // Cancelled or failed: the cover stays, with its Unlock button.
                    if (prompt === mine) prompt = null
                }
            })
        } catch (_: Exception) {
            prompt = null
        }
    }

    /** The screen lock was left without unlocking: the cover stays with its button, and is not asked about again by itself. */
    private var refused = false

    /** Android 9's own prompt takes no PIN (and has no such call): its screen-lock screen instead, by fingerprint or PIN. */
    private fun askScreenLock(a: Activity, name: String) {
        @Suppress("DEPRECATION")
        val ask = a.getSystemService(KeyguardManager::class.java)?.createConfirmDeviceCredentialIntent(a.getString(R.string.lock_prompt_title, name), null) ?: return
        prompt = Any()
        @Suppress("DEPRECATION")
        runCatching {
            val f = ScreenLock().apply { arguments = android.os.Bundle().apply { putParcelable("ask", ask) } }
            a.fragmentManager.beginTransaction().add(f, "screen-lock").commitAllowingStateLoss()
        }.onFailure { prompt = null }
    }

    /** Takes the answer of Android's screen-lock screen, whichever screen of the app asked. */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    class ScreenLock : android.app.Fragment() {
        override fun onCreate(state: android.os.Bundle?) {
            super.onCreate(state)
            if (state == null) arguments?.getParcelable<android.content.Intent>("ask")?.let { startActivityForResult(it, 1) }
        }

        override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
            prompt = null
            if (resultCode == Activity.RESULT_OK) {
                unlocked = true
                unlockedAt = SystemClock.elapsedRealtime()
                uncoverAll()
            } else refused = true
            fragmentManager?.beginTransaction()?.remove(this)?.commitAllowingStateLoss()
        }
    }

    private fun cover(a: Activity) {
        if (covers[a] != null) { covers[a]?.bringToFront(); return }
        val root = a.window.decorView as? ViewGroup ?: return
        val c = config(a)
        val dark = (a.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val bg = c?.backgroundColor ?: if (dark) Color.rgb(18, 18, 18) else Color.WHITE
        val fg = if (Color.luminance(bg) > 0.5f) Color.BLACK else Color.WHITE
        fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), a.resources.displayMetrics).toInt()
        val column = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(a).apply { setImageDrawable(a.packageManager.getApplicationIcon(a.applicationInfo)) }, LinearLayout.LayoutParams(dp(96), dp(96)))
            addView(TextView(a).apply {
                text = c?.name ?: a.title
                setTextColor(fg)
                textSize = 20f
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(24))
            })
            addView(Button(a).apply {
                text = a.getString(R.string.lock_unlock)
                setOnClickListener { prompt(a) }
            })
        }
        val v = FrameLayout(a).apply {
            setBackgroundColor(bg)
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        root.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        covers[a] = v
        // Screen readers must not read the page under the cover either.
        a.findViewById<View>(android.R.id.content)?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Back leaves the app instead of reaching the page under the cover.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback { a.moveTaskToBack(true) }
            a.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb)
            backCallbacks[a] = cb
        }
    }

    /** True while [a] is covered (Back below Android 13 then leaves the app). */
    fun isCovered(a: Activity) = covers[a] != null

    /** Runs [then] now, or once the user has unlocked [a] (from onResume on: the cover is put up there). The latest one only of each [what]. */
    fun whenOpen(a: Activity, what: String = "", then: () -> Unit) { if (isCovered(a)) waiting.getOrPut(a) { LinkedHashMap() }[what] = then else then() }

    private fun uncover(a: Activity) {
        val v = covers.remove(a) ?: return
        waiting.remove(a)?.values?.forEach { then -> a.window.decorView.post { if (!a.isFinishing && !a.isDestroyed) then() } }
        (v.parent as? ViewGroup)?.removeView(v)
        a.findViewById<View>(android.R.id.content)?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            (backCallbacks.remove(a) as? OnBackInvokedCallback)?.let(a.onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
        }
    }

    private fun uncoverAll() { covers.keys.toList().forEach(::uncover) }
}
