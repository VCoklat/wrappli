package net.wzmn.wrappli.manager

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.atomic.AtomicInteger

/**
 * Asks for the phone's fingerprint, face or screen lock before an app's lock is weakened (turned
 * off, or set to lock less often) in Wrappli: otherwise anyone holding the unlocked phone could
 * open Wrappli and switch the lock off (owner's request). The same kinds of proof as the app's own
 * lock. A phone without a screen lock has nothing to ask (and the app lock does nothing there).
 */
object ConfirmIdentity {
    private val nextKey = AtomicInteger()

    fun ask(activity: Activity, title: String, subtitle: String, onConfirmed: () -> Unit) {
        val km = ApiCompat.service<KeyguardManager>(activity)
        if (!ApiCompat.isDeviceSecure(km)) { onConfirmed(); return }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val b = BiometricPrompt.Builder(activity).setTitle(title).setSubtitle(subtitle)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            } else {
                @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
            }
            runCatching {
                b.build().authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onConfirmed()
                })
            }
            return
        }
        @Suppress("DEPRECATION")
        val confirm = km?.createConfirmDeviceCredentialIntent(title, subtitle)
        if (confirm == null || activity !is ComponentActivity) { onConfirmed(); return }
        var launcher: ActivityResultLauncher<android.content.Intent>? = null
        launcher = activity.activityResultRegistry.register(
            "wrappli-confirm-${nextKey.incrementAndGet()}",
            ActivityResultContracts.StartActivityForResult(),
        ) { res ->
            launcher?.unregister()
            if (res.resultCode == Activity.RESULT_OK) onConfirmed()
        }
        runCatching { launcher.launch(confirm) }.onFailure { launcher.unregister() }
    }
}
