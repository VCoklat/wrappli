package net.wzmn.wrappli.shell

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * The phone's loudspeaker for calls made in a page. The engine puts the phone in "a call" while a page uses the microphone,
 * and names its loudspeaker and earpiece to pages on some phones only: a site had no way to offer the button that every
 * telephone has. The app's own site may ask for it (`wrappliSpeaker.postMessage("on" | "off" | "end")`), once the user let
 * the app use the microphone.
 */
internal object CallSound {
    fun install(w: WebView, activity: Activity, config: ShellConfig) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        val origin = config.startUrl.let { "${it.scheme}://${it.encodedAuthority}" }
        val app = activity.applicationContext
        runCatching {
            WebViewCompat.addWebMessageListener(w, "wrappliSpeaker", setOf(origin)) { _, message, _, isMainFrame, _ ->
                if (isMainFrame && app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    runCatching { set(app, message.data) }.onFailure { Log.w("Wrappli", "loudspeaker: $it") }
                }
            }
        }.onFailure { Log.w("Wrappli", "loudspeaker: $it") }
    }

    private fun set(ctx: Context, what: String?) {
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 31) {
            val kind = when (what) {
                "on" -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                "off" -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                else -> { audio.clearCommunicationDevice(); return }
            }
            // A tablet has no earpiece: as Android chooses then.
            audio.availableCommunicationDevices.firstOrNull { it.type == kind }?.let(audio::setCommunicationDevice) ?: audio.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = what == "on"
        }
        Log.i("Wrappli", "loudspeaker $what (mode ${audio.mode})")
    }
}
