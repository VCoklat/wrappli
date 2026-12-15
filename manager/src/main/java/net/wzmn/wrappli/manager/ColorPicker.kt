package net.wzmn.wrappli.manager

import androidx.compose.foundation.background
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import net.wzmn.wrappli.webmanifest.CssColor

private val PALETTE = listOf(
    0xffffffff, 0xff000000, 0xff212121, 0xff607d8b, 0xfff44336, 0xffe91e63, 0xff9c27b0, 0xff673ab7,
    0xff3f51b5, 0xff2196f3, 0xff03a9f4, 0xff00bcd4, 0xff009688, 0xff4caf50, 0xff8bc34a, 0xffcddc39,
    0xffffeb3b, 0xffffc107, 0xffff9800, 0xffff5722, 0xff795548,
).map { it.toInt() }

/**
 * A color setting row: its name and a swatch; tapping opens the picker.
 * @param suggestions colors worth offering first (e.g. the site's own).
 * @param allowNone shows a "None" choice, which sets an empty value.
 * @param logoColors the icon's main colors; offered with their opposites.
 * @param onReset shown as a small "back to the site's color" button when not null.
 */
@Composable
fun ColorField(label: String, hex: String, onChange: (String) -> Unit, suggestions: List<Int> = emptyList(), allowNone: Boolean = false, logoColors: List<Int> = emptyList(), onReset: (() -> Unit)? = null, allowTransparent: Boolean = false, icon: IconOnColor? = null, blend: BlendChoice? = null) {
    var open by remember { mutableStateOf(false) }
    val color = CssColor.parse(hex)
    Row(
        // Same height with or without the reset button, so the form does not jump.
        Modifier.fillMaxWidth().wideRow().clickable { open = true }.padding(horizontal = ROW_INSET).heightIn(min = 56.dp).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(end = 16.dp))
        if (color == null || CssColor.isTransparent(color)) {
            Text(stringResource(if (color == null) R.string.scr_color_automatic else R.string.scr_color_transparent), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
        }
        if (onReset != null) {
            IconButton(onClick = onReset) { Icon(UiIcons.Undo, contentDescription = stringResource(R.string.scr_color_back_to_site), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Swatch(color, 28)
        Spacer(Modifier.width(12.dp))
    }
    if (open) {
        ColorPickerDialog(
            title = label, initial = color, suggestions = suggestions, allowNone = allowNone, logoColors = logoColors, allowTransparent = allowTransparent, icon = icon, blend = blend,
            onDismiss = { open = false },
            onPick = { picked -> onChange(picked?.let(CssColor::toHex).orEmpty()); open = false },
        )
    }
}

@Composable
private fun Swatch(color: Int?, size: Int, selected: Boolean = false, onClick: (() -> Unit)? = null) {
    var m = Modifier.size(size.dp).clip(CircleShape)
        .background(color?.takeUnless(CssColor::isTransparent)?.let { Color(it or 0xff000000.toInt()) } ?: Color.Transparent)
        .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
    if (onClick != null) m = m.clickable(onClick = onClick)
    Box(m)
}

/**
 * Swatches in one line that scrolls sideways; an edge fades out where more colors are hidden, so
 * it shows there is more to scroll.
 */
@Composable
private fun SwatchRow(content: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    val fade = 28.dp
    Row(
        Modifier.fillMaxWidth()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                val w = fade.toPx()
                // Scroll positions run from the start side (the right one in right-to-left).
                val rtl = layoutDirection == LayoutDirection.Rtl
                val moreAtStart = scroll.value > 0
                val moreAtEnd = scroll.value < scroll.maxValue
                val moreLeft = if (rtl) moreAtEnd else moreAtStart
                val moreRight = if (rtl) moreAtStart else moreAtEnd
                if (moreLeft) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = w), size = Size(w, size.height), blendMode = BlendMode.DstIn)
                if (moreRight) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - w, endX = size.width), topLeft = Offset(size.width - w, 0f), size = Size(w, size.height), blendMode = BlendMode.DstIn)
            }
            .horizontalScroll(scroll)
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** A swatch for "transparent": a grey and white checkerboard. */
@Composable
private fun TransparentSwatch(size: Int, selected: Boolean, onClick: () -> Unit) {
    val description = stringResource(R.string.scr_color_transparent)
    Box(
        Modifier.size(size.dp).clip(CircleShape)
            .drawBehind {
                val n = 4
                val cell = this.size.width / n
                for (i in 0 until n) for (j in 0 until n) {
                    drawRect(if ((i + j) % 2 == 0) Color.White else Color(0xffbdbdbd), Offset(i * cell, j * cell), Size(cell, cell))
                }
            }
            .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
            .semantics { contentDescription = description }
            .clickable(onClick = onClick),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorPickerDialog(
    title: String,
    initial: Int?,
    suggestions: List<Int>,
    allowNone: Boolean,
    logoColors: List<Int>,
    allowTransparent: Boolean = false,
    icon: IconOnColor? = null,
    blend: BlendChoice? = null,
    onDismiss: () -> Unit,
    onPick: (Int?) -> Unit,
) {
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(initial ?: 0xff2196f3.toInt(), it) } }
    var h by remember { mutableFloatStateOf(hsv[0]) }
    var s by remember { mutableFloatStateOf(hsv[1]) }
    var v by remember { mutableFloatStateOf(hsv[2]) }
    // Opened without a color: nothing is chosen until the user picks one, and OK keeps it that
    // way (no color, or the automatic one), instead of saving the sliders' starting blue.
    var none by remember { mutableStateOf(initial == null) }
    // "Transparent" chosen: no color drawn at all (only where [allowTransparent]).
    var clear by remember { mutableStateOf(initial != null && CssColor.isTransparent(initial)) }
    val current = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))
    var hexText by remember { mutableStateOf(initial?.let(CssColor::toHex).orEmpty()) }
    fun picked() { none = false; clear = false }
    var mode by remember { mutableStateOf(blend?.initial.orEmpty()) }

    fun set(c: Int) {
        val a = FloatArray(3)
        android.graphics.Color.colorToHSV(c, a)
        h = a[0]; s = a[1]; v = a[2]
        picked()
        hexText = CssColor.toHex(c)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        // Nearly the whole screen width (the platform default leaves wide margins on phones).
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        title = { Text(title) },
        confirmButton = { TextButton(onClick = { if (blend != null && !none) blend.onPick(mode); onPick(if (clear) CssColor.TRANSPARENT else if (none) null else current) }) { Text(stringResource(R.string.scr_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.scr_cancel)) } },
        text = {
            // Before and after stay in sight; only the controls below them scroll.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // A color laid over the icon: the icon as it comes out, before and now, and how it blends.
                if (blend != null) {
                    val before = blend.preview(initial, blend.initial)
                    val now = blend.preview(if (none) null else current, mode)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        BlendShown(before, initial, stringResource(R.string.scr_color_before)) { if (initial == null) none = true else set(initial); mode = blend.initial }
                        BlendShown(now, if (none) null else current, stringResource(R.string.scr_color_new), null)
                    }
                }
                // The icon itself on the color, before and now, so the choice is made by eye.
                else if (icon != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    @Composable fun Shown(c: Int?, caption: String, onClick: (() -> Unit)?) {
                        Column(
                            Modifier.clip(RoundedCornerShape(8.dp)).let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val shown = Color((c ?: icon.automatic) or 0xff000000.toInt())
                            Box(Modifier.size(80.dp)) {
                                Box(Modifier.size(72.dp)) {
                                    androidx.compose.foundation.Image(icon.plate, null, Modifier.matchParentSize(),
                                        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(shown))
                                    androidx.compose.foundation.Image(icon.image, null, Modifier.matchParentSize())
                                }
                                // The color itself, as a badge: always visible, even where the
                                // picture covers the whole icon.
                                Box(
                                    Modifier.align(Alignment.BottomEnd).size(26.dp).clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp)
                                        .clip(CircleShape).background(shown)
                                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                                )
                            }
                            Text(caption, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Shown(initial, stringResource(R.string.scr_color_before)) { initial?.let(::set) }
                    Shown(if (none) null else current, stringResource(R.string.scr_color_new), null)
                }
                // Before / after. Tapping "Before" goes back to the color the dialog opened with.
                else Row(Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))) {
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .background(initial?.takeUnless(CssColor::isTransparent)?.let { Color(it or 0xff000000.toInt()) } ?: Color.Transparent)
                            .clickable { if (initial == null) none = true else if (CssColor.isTransparent(initial)) { clear = true; hexText = "transparent" } else set(initial) },
                        contentAlignment = Alignment.Center,
                    ) { Text(stringResource(R.string.scr_color_before), color = labelColor(initial?.takeUnless(CssColor::isTransparent)), style = MaterialTheme.typography.labelMedium) }
                    Box(
                        Modifier.weight(1f).fillMaxHeight().background(if (none || clear) Color.Transparent else Color(current)),
                        contentAlignment = Alignment.Center,
                    ) { Text(stringResource(if (clear) R.string.scr_color_transparent else if (!none) R.string.scr_color_new else if (allowNone) R.string.scr_color_none else R.string.scr_color_automatic), color = labelColor(if (none || clear) null else current), style = MaterialTheme.typography.labelMedium) }
                }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (blend != null) {
                    Text(stringResource(R.string.scr_color_how_blends), style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((key, label) in blend.modes) androidx.compose.material3.FilterChip(
                            selected = IconTintMode.base(mode) == key,
                            onClick = {
                                // "All but one color" starts with the icon's main color as the one kept.
                                mode = if (key == IconTintMode.KEEP) IconTintMode.kept(mode)?.let(IconTintMode::keep) ?: IconTintMode.keep(blend.keepColors.firstOrNull() ?: 0xffffffff.toInt()) else key
                            },
                            label = { Text(label.first) },
                        )
                    }
                    Text(blend.modes.firstOrNull { it.first == IconTintMode.base(mode) }?.second?.second.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    IconTintMode.kept(mode)?.let { kept ->
                        Text(stringResource(R.string.scr_color_keep_title), style = MaterialTheme.typography.labelMedium)
                        SwatchRow {
                            val choices = (blend.keepColors.map { it or 0xff000000.toInt() } + kept).distinct()
                            for (c in choices) Swatch(c, 28, selected = (c and 0xffffff) == (kept and 0xffffff)) { mode = IconTintMode.keep(c) }
                        }
                        var keepText by remember(kept) { mutableStateOf(CssColor.toHex(kept)) }
                        OutlinedTextField(
                            value = keepText,
                            onValueChange = { t -> keepText = t; CssColor.parse(t)?.takeUnless(CssColor::isTransparent)?.let { mode = IconTintMode.keep(it) } },
                            label = { Text(stringResource(R.string.scr_color_keep_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().remoteLeavesField(), keyboardOptions = remoteKeyboard(),
                        )
                    }
                }

                Text(stringResource(R.string.scr_color_hue), style = MaterialTheme.typography.labelMedium)
                Box(
                    Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(
                        Brush.horizontalGradient((0..6).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) }),
                    ),
                )
                Slider(value = h, onValueChange = { h = it; picked(); hexText = CssColor.toHex(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))) }, valueRange = 0f..360f)
                Text(stringResource(R.string.scr_color_saturation), style = MaterialTheme.typography.labelMedium)
                Slider(value = s, onValueChange = { s = it; picked(); hexText = CssColor.toHex(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))) })
                Text(stringResource(R.string.scr_color_brightness), style = MaterialTheme.typography.labelMedium)
                Slider(value = v, onValueChange = { v = it; picked(); hexText = CssColor.toHex(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))) })

                @Composable
                fun Swatches(label: String?, colors: List<Int>, withTransparent: Boolean = false) {
                    if (colors.isEmpty()) return
                    if (label != null) Text(label, style = MaterialTheme.typography.labelMedium)
                    SwatchRow {
                        // "No color at all" comes first among the plain colors, as a checkerboard.
                        if (withTransparent) TransparentSwatch(28, selected = clear) { none = false; clear = true; hexText = "transparent" }
                        for (c in colors) Swatch(c, 28, selected = !none && !clear && (c and 0xffffff) == (current and 0xffffff)) { set(c) }
                    }
                }
                val opaque = { l: List<Int> -> l.map { it or 0xff000000.toInt() }.distinct() }
                val fromLogo = opaque(logoColors)
                val fromSite = opaque(suggestions)
                Swatches(stringResource(R.string.scr_color_from_site), fromSite)
                Swatches(stringResource(R.string.scr_color_from_icon), fromLogo)
                Swatches(stringResource(R.string.scr_color_opposite), opaque(fromLogo.map(Icons::inverse)) - fromLogo.toSet())
                Swatches(if (fromLogo.isEmpty() && fromSite.isEmpty()) null else stringResource(R.string.scr_color_more), opaque(listOfNotNull(initial?.takeUnless(CssColor::isTransparent)) + PALETTE) - fromSite.toSet(), withTransparent = allowTransparent)
                OutlinedTextField(
                    value = hexText,
                    onValueChange = { t -> hexText = t; CssColor.parse(t)?.let { c ->
                        if (CssColor.isTransparent(c)) { if (allowTransparent) { none = false; clear = true } }
                        else { val a = FloatArray(3); android.graphics.Color.colorToHSV(c, a); h = a[0]; s = a[1]; v = a[2]; picked() }
                    } },
                    label = { Text(stringResource(R.string.scr_color_code_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (allowNone) TextButton(onClick = { none = true }) { Text(stringResource(R.string.scr_color_no_color)) }
            }
            }
        },
    )
}

/**
 * For a color blended into the icon's image: the ways it can blend ([modes]: key to name and
 * explanation), the one in use, and the icon as it comes out with a color and a way ([preview]).
 */
class BlendChoice(
    val modes: List<Pair<String, Pair<String, String>>>,
    val initial: String,
    val onPick: (String) -> Unit,
    val preview: @Composable (Int?, String) -> IconOnColor?,
    /** Colors offered as the one to keep ("All but one color"): the image's own, exactly. */
    val keepColors: List<Int> = emptyList(),
)

/** The icon with the blended color (its own background behind), and the color as a badge. */
@Composable
private fun BlendShown(icon: IconOnColor?, color: Int?, caption: String, onClick: (() -> Unit)?) {
    Column(
        Modifier.clip(RoundedCornerShape(8.dp)).let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(80.dp)) {
            if (icon != null) Box(Modifier.size(72.dp)) {
                androidx.compose.foundation.Image(icon.plate, null, Modifier.matchParentSize(),
                    colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color(icon.automatic or 0xff000000.toInt())))
                androidx.compose.foundation.Image(icon.image, null, Modifier.matchParentSize())
            }
            Box(Modifier.align(Alignment.BottomEnd).size(26.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp)) {
                if (color == null) Text("–", Modifier.align(Alignment.Center), style = MaterialTheme.typography.labelSmall)
                else Box(Modifier.matchParentSize().clip(CircleShape).background(Color(color or 0xff000000.toInt())).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
            }
        }
        Text(if (color == null) stringResource(R.string.scr_color_caption_none, caption) else caption, style = MaterialTheme.typography.labelMedium)
    }
}

/** The icon drawn over a color in the picker ([Icons.pickerLayers]); [automatic] = with no color chosen. */
class IconOnColor(val plate: androidx.compose.ui.graphics.ImageBitmap, val image: androidx.compose.ui.graphics.ImageBitmap, val automatic: Int)

@Composable
private fun labelColor(background: Int?): Color {
    if (background == null) return MaterialTheme.colorScheme.onSurface
    val r = (background shr 16) and 0xff; val g = (background shr 8) and 0xff; val b = background and 0xff
    return if (0.299 * r + 0.587 * g + 0.114 * b > 160) Color.Black else Color.White
}
