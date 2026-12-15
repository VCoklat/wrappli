package net.wzmn.wrappli.manager

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * Wrappli's own light or dark look: like the phone, or always light / dark. On Android 12+ it is
 * also handed to the system (per-app night mode), so the status bar icons and system dialogs follow.
 */
object ThemeSetting {
    const val SYSTEM = "system"
    const val LIGHT = "light"
    const val DARK = "dark"
    private const val KEY = "theme"

    var value by mutableStateOf(SYSTEM)
        private set

    fun load(context: Context) {
        value = prefs(context).getString(KEY, SYSTEM) ?: SYSTEM
    }

    fun set(context: Context, v: String) {
        value = v
        prefs(context).edit().putString(KEY, v).apply()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(
                when (v) {
                    LIGHT -> UiModeManager.MODE_NIGHT_NO
                    DARK -> UiModeManager.MODE_NIGHT_YES
                    else -> if (Tv.isTv(context)) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_AUTO
                },
            )
        }
    }

    /** On a TV, where nothing chosen means dark ([isDark]), "like the phone" is not offered. */
    fun onTv(context: Context, theme: String) = if (theme == SYSTEM && Tv.isTv(context)) DARK else theme

    /** Nothing chosen: as the phone is; dark on a TV (TVs say "light" though their own screens are dark). */
    @Composable
    fun isDark(): Boolean = when (value) {
        LIGHT -> false
        DARK -> true
        else -> isSystemInDarkTheme() || Tv.isTv(LocalContext.current)
    }

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}

/**
 * Wrappli's colors: the phone's own (Material You) on Android 12+, where they exist; the
 * standard Material colors before (dynamic colors crash on Android 10 and 11).
 */
fun appColors(context: android.content.Context, dark: Boolean): androidx.compose.material3.ColorScheme =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        if (dark) androidx.compose.material3.dynamicDarkColorScheme(context) else androidx.compose.material3.dynamicLightColorScheme(context)
    } else {
        if (dark) androidx.compose.material3.darkColorScheme() else androidx.compose.material3.lightColorScheme()
    }
