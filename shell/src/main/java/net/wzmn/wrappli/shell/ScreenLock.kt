package net.wzmn.wrappli.shell

import android.app.Activity
import android.app.Fragment
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle

/**
 * Android's own screen-lock screen (fingerprint, PIN or pattern), for Android 9: its fingerprint prompt takes no PIN, and
 * the calls that let it came with Android 10. Takes the answer itself, whichever screen of the app asked.
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class ScreenLock : Fragment() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) arguments?.getParcelable<Intent>(ASK)?.let { startActivityForResult(it, 1) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        fragmentManager?.beginTransaction()?.remove(this)?.commitAllowingStateLoss()
        val then = answer
        answer = null
        then?.invoke(resultCode == Activity.RESULT_OK)
    }

    companion object {
        private const val ASK = "ask"
        /** Kept here: the screen may be made again while the lock is shown. */
        private var answer: ((Boolean) -> Unit)? = null

        /** False: it cannot be asked (no screen lock). */
        fun ask(a: Activity, title: String, text: String?, then: (Boolean) -> Unit): Boolean {
            val intent = a.getSystemService(KeyguardManager::class.java)?.createConfirmDeviceCredentialIntent(title, text) ?: return false
            answer = then
            return runCatching {
                val f = ScreenLock().apply { arguments = Bundle().apply { putParcelable(ASK, intent) } }
                a.fragmentManager.beginTransaction().add(f, "screen-lock").commitAllowingStateLoss()
            }.onFailure { answer = null }.isSuccess
        }
    }
}
