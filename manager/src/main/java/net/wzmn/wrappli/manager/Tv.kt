package net.wzmn.wrappli.manager

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Android TV: Wrappli used with a remote. */
object Tv {
    @Volatile private var known: Boolean? = null

    fun isTv(context: Context): Boolean = known ?: run {
        (context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)).also { known = it }
    }
}

/**
 * On a TV, the remote's up and down arrows leave a one-line text field (to the button under it)
 * instead of moving the text cursor to the start or end, where they were stuck.
 */
@Composable
fun Modifier.remoteLeavesField(): Modifier {
    if (!Tv.isTv(LocalContext.current)) return this
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val typing = LocalTyping.current
    val scope = rememberCoroutineScope()
    return onPreviewKeyEvent { e ->
        when (e.key) {
            Key.DirectionDown -> e.type == KeyEventType.KeyDown && focus.moveFocus(FocusDirection.Down)
            Key.DirectionUp -> e.type == KeyEventType.KeyDown && focus.moveFocus(FocusDirection.Up)
            // OK opens the keyboard ([remoteKeyboard] keeps it closed while moving through).
            Key.DirectionCenter -> {
                if (e.type == KeyEventType.KeyUp) {
                    typing.value = true
                    scope.launch { delay(120); keyboard?.show() }
                }
                true
            }
            else -> false
        }
    }
}

/**
 * On a TV, the keyboard opens only when OK is pressed on the field, not whenever the remote passes
 * over it (it covered half the screen and took the arrows on the way to the button under it).
 * [tvAction]: what the keyboard's confirm key does on a TV only; a phone keeps [base]'s.
 */
@Composable
fun remoteKeyboard(base: KeyboardOptions = KeyboardOptions.Default, tvAction: ImeAction = base.imeAction): KeyboardOptions =
    if (Tv.isTv(LocalContext.current)) base.copy(showKeyboardOnFocus = false, imeAction = tvAction) else base

/**
 * Wrappli's theme; on a TV, with a strong highlight on what the remote is on (Material's own focus
 * shade is 10%, hard to see from across the room: "Update all" looked unchanged when focused).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun WrappliTheme(colorScheme: ColorScheme, content: @Composable () -> Unit) = MaterialTheme(colorScheme = colorScheme) {
    if (!Tv.isTv(LocalContext.current)) content()
    else {
        val typing = remember { MutableStateFlow(false) }
        CompositionLocalProvider(
            LocalRippleConfiguration provides RippleConfiguration(rippleAlpha = RippleAlpha(0.16f, 0.36f, 0.08f, 0.24f)),
            LocalTyping provides typing,
        ) {
            // A field that gets the focus asks for the keyboard at once (also with showKeyboardOnFocus
            // off): it waits here until OK is pressed on it.
            InterceptPlatformTextInput(
                interceptor = { request, next ->
                    typing.value = false
                    typing.first { it }
                    next.startInputMethod(request)
                },
                content = content,
            )
        }
    }
}

/** On a TV: OK was pressed on the text field that has the focus ([WrappliTheme]). */
private val LocalTyping = staticCompositionLocalOf { MutableStateFlow(false) }

/** Room between a row's words and the edge of its highlight ([wideRow]). */
val ROW_INSET = 12.dp

/**
 * A row to press, whose highlight reaches [ROW_INSET] past its words on both sides, with round
 * corners: the words stay in line with the rest of the screen, and the highlight does not cut them
 * at its edge. Follow the clickable with `padding(horizontal = ROW_INSET)`.
 */
fun Modifier.wideRow(): Modifier = layout { measurable, constraints ->
    val extra = 2 * ROW_INSET.roundToPx()
    val wide = if (constraints.hasBoundedWidth) {
        constraints.copy(minWidth = if (constraints.hasFixedWidth) constraints.maxWidth + extra else constraints.minWidth, maxWidth = constraints.maxWidth + extra)
    } else constraints
    val p = measurable.measure(wide)
    layout(p.width - extra, p.height) { p.place(-extra / 2, 0) }
}.clip(RoundedCornerShape(12.dp))

/** On a TV: OK held down on this (or the remote's menu key) does [action], as a long press does on a phone. */
@Composable
fun Modifier.holdOk(action: () -> Unit): Modifier {
    if (!Tv.isTv(LocalContext.current)) return this
    val held = remember { booleanArrayOf(false) }
    return onPreviewKeyEvent { e ->
        val ok = e.key == Key.DirectionCenter || e.key == Key.Enter
        when {
            e.key == Key.Menu -> { if (e.type == KeyEventType.KeyUp) action(); true }
            !ok -> false
            e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount > 0 -> { if (!held[0]) { held[0] = true; action() }; true }
            // The release that ends a hold is not a press of the app.
            e.type == KeyEventType.KeyUp && held[0] -> { held[0] = false; true }
            else -> { held[0] = false; false }
        }
    }
}
