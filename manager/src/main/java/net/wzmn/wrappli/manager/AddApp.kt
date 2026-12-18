package net.wzmn.wrappli.manager

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * A new app: one field for a site's name or its address. A name is looked up in Wikidata ([SiteSearch]):
 * each result shows its official address, and is picked with a tap, never on its own. An address goes straight to the
 * site's preview ([DraftScreen]). A name is searched only on the keyboard's Search or a space, never letter by letter.
 */
@Composable
internal fun AddAppScreen(c: ManagerController, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<SiteSearch.Result>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(0) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val address = SiteSearch.isAddress(text)
    // Only when asked: the keyboard's Search, or a space after a word. Nothing is sent while a word is being typed.
    LaunchedEffect(asked) {
        val q = text.trim()
        failed = false
        if (asked == 0 || address || q.length < 2) return@LaunchedEffect
        searching = true
        results = try { SiteSearch.search(ctx, q) } catch (_: Exception) { failed = true; null }
        searching = false
    }
    fun go(url: String) { c.startDraft(url); onBack() }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        TopBar(stringResource(R.string.add_title), onBack)
        OutlinedTextField(
            value = text, onValueChange = { v ->
                val spaced = v.endsWith(' ') && !text.endsWith(' ') && v.length > text.length
                text = v
                if (spaced) asked++
            },
            placeholder = { Text(stringResource(R.string.add_field)) },
            leadingIcon = { Icon(UiIcons.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focus).remoteLeavesField(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = if (address) ImeAction.Go else ImeAction.Search),
            keyboardActions = KeyboardActions(
                onGo = { if (address && !c.busy) go(text) },
                onSearch = { if (address) go(text) else asked++ },
            ),
        )
        Text(
            stringResource(R.string.add_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 6.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            if (address) item {
                ResultRow(null, text.trim(), stringResource(R.string.add_open_address), null, onClick = { go(text) })
            }
            results?.takeIf { !address }?.let { list ->
                items(list, key = { it.host }) { r ->
                    val logo by produceState<android.graphics.Bitmap?>(null, r.logo) { value = r.logo?.let { SiteSearch.logoBitmap(ctx, it) } }
                    ResultRow(logo, r.name, r.plainHost, r.description, official = true, warn = r.confusable, letter = r.name) { go(r.url) }
                }
                if (list.isEmpty() && !searching) item { Note(stringResource(R.string.add_none)) }
            }
            if (failed) item { Note(stringResource(R.string.add_failed)) }
            if (searching) item {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
            if (results != null && !address && !searching) item {
                Text(
                    stringResource(R.string.add_source), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 28.dp, vertical = 16.dp))
}

@Composable
private fun ResultRow(
    logo: android.graphics.Bitmap?, title: String, address: String, description: String?,
    official: Boolean = false, warn: Boolean = false, letter: String? = null, onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            when {
                logo != null -> Image(logo.asImageBitmap(), contentDescription = null, modifier = Modifier.size(30.dp))
                letter != null -> Text(letter.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Icon(UiIcons.Language, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(address, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (description != null) Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (warn) Text(stringResource(R.string.add_confusable), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            else if (official) Text("✓ " + stringResource(R.string.add_official), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** The new app being made, then ready: the ring fills around its icon; at the end Open and Add to home screen. */
@Composable
internal fun CreatingScreen(c: ManagerController, k: Creating) {
    BackHandler { if (k.phase == Creating.Phase.READY || k.phase == Creating.Phase.FAILED) c.leaveCreating() }
    val done = k.phase == Creating.Phase.READY
    val target = when (k.phase) { Creating.Phase.BUILDING -> 0.45f; Creating.Phase.INSTALLING -> 0.8f; else -> 1f }
    val progress by animateFloatAsState(target, tween(if (done) 400 else 1600), label = "progress")
    val spin by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "spin")
    val ring = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(176.dp), contentAlignment = Alignment.Center) {
            if (!done) Canvas(Modifier.fillMaxSize()) {
                val w = 4.dp.toPx()
                val box = Size(size.width - w, size.height - w)
                drawArc(track, 0f, 360f, false, Offset(w / 2, w / 2), box, style = Stroke(w))
                drawArc(ring, -90f + if (k.phase == Creating.Phase.FAILED) 0f else spin * 0.15f, 360f * progress, false, Offset(w / 2, w / 2), box, style = Stroke(w, cap = StrokeCap.Round))
            }
            Box(Modifier.size(if (done) 140.dp else 120.dp)) {
                AppIcon(k.icon, if (done) 140 else 120)
                if (done) Box(
                    Modifier.align(Alignment.BottomEnd).size(42.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface).padding(4.dp)
                        .clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) { Icon(UiIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary) }
            }
        }
        Spacer(Modifier.height(24.dp))
        Text(
            stringResource(if (done) R.string.add_ready else R.string.add_creating, k.label),
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        when (k.phase) {
            Creating.Phase.FAILED -> Text(k.error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            Creating.Phase.READY -> {}
            else -> Column(horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Step(true, stringResource(R.string.add_step_read))
                Step(k.phase == Creating.Phase.INSTALLING, stringResource(R.string.add_step_icon))
                Step(false, stringResource(R.string.add_step_install))
            }
        }
        // Android asks before the first install of an app (when Wrappli may not install silently).
        if (c.awaitingConfirmation) {
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = { c.showConfirmation() }) { Text(stringResource(R.string.main_confirm_install)) }
        }
        Spacer(Modifier.weight(1f))
        when (k.phase) {
            Creating.Phase.READY -> {
                Button(onClick = { c.leaveCreating(); c.open(k.packageName) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_open)) }
                if (c.homeScreenSupported) FilledTonalButton(
                    onClick = { AppStore.get(c.context, k.packageName)?.let(c::addToHomeScreen); c.leaveCreating() },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) { Text(stringResource(R.string.main_add_to_home_screen)) }
                androidx.compose.material3.TextButton(onClick = { c.leaveCreating() }, modifier = Modifier.padding(top = 4.dp)) { Text(stringResource(R.string.main_done)) }
            }
            Creating.Phase.FAILED -> Button(onClick = { c.leaveCreating() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.main_done)) }
            else -> {}
        }
    }
}

@Composable
private fun Step(done: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (done) Icon(UiIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        else androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (done) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
