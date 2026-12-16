package net.wzmn.wrappli.manager

import android.content.Context
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/**
 * Links in other apps, for every app at once: a tapped link to another site that an app on the
 * phone opens (not only browsers). A general mode, and the apps the user already decided about,
 * from an app's question ("Always do this for …"). The apps get it with their status
 * ([ShellLinkProvider]); the app asks and opens ([net.wzmn.wrappli.shell.OtherApps]).
 */
object OtherAppLinks {
    const val ASK = "ask"
    const val OPEN = "open"
    const val STAY = "stay"

    class Choice(val pkg: String, val label: String, val open: Boolean)

    /** The first note ([TemplateNotes]) of apps that other apps can sign in through. */
    private const val SIGN_IN_SINCE = 57

    /** Two separate questions with the same answers: links to a site, and signing in with its account. */
    enum class Kind(val modeKey: String, val appsKey: String) { LINKS("mode", "apps"), SIGN_IN("signInMode", "signInApps") }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("otherApps", Context.MODE_PRIVATE)

    fun mode(ctx: Context, kind: Kind): String = prefs(ctx).getString(kind.modeKey, ASK).takeIf { it in listOf(ASK, OPEN, STAY) } ?: ASK

    fun setMode(ctx: Context, kind: Kind, mode: String) = prefs(ctx).edit().putString(kind.modeKey, mode).apply()

    fun choices(ctx: Context, kind: Kind): List<Choice> {
        val o = runCatching { JSONObject(prefs(ctx).getString(kind.appsKey, "{}")!!) }.getOrNull() ?: return emptyList()
        return o.keys().asSequence().mapNotNull { k ->
            o.optJSONObject(k)?.let { Choice(k, it.optString("label", k), it.optBoolean("open")) }
        }.sortedBy { it.label.lowercase() }.toList()
    }

    @Synchronized
    fun set(ctx: Context, kind: Kind, pkg: String, label: String?, open: Boolean?) {
        val o = runCatching { JSONObject(prefs(ctx).getString(kind.appsKey, "{}")!!) }.getOrNull() ?: JSONObject()
        if (open == null) o.remove(pkg)
        else o.put(pkg, JSONObject().put("label", label ?: o.optJSONObject(pkg)?.optString("label") ?: pkg).put("open", open))
        prefs(ctx).edit().putString(kind.appsKey, o.toString()).apply()
    }

    /** An app's "Always do this for …". */
    fun fromApp(ctx: Context, extras: Bundle?): Bundle? {
        val pkg = extras?.getString("package")?.takeIf { it.length < 256 && it.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) } ?: return null
        val label = extras.getString("label")?.trim()?.take(100)?.takeIf { it.isNotEmpty() } ?: pkg
        set(ctx, if (extras.getBoolean("signIn")) Kind.SIGN_IN else Kind.LINKS, pkg, label, extras.getBoolean("open"))
        return Bundle()
    }

    /** Into the app's status answer. */
    fun putInto(ctx: Context, out: Bundle) {
        val all = choices(ctx, Kind.LINKS)
        out.putString("otherAppsMode", mode(ctx, Kind.LINKS))
        out.putStringArrayList("otherAppsOpen", ArrayList(all.filter { it.open }.map { it.pkg }))
        out.putStringArrayList("otherAppsStay", ArrayList(all.filter { !it.open }.map { it.pkg }))
        val signIn = choices(ctx, Kind.SIGN_IN)
        out.putString("signInMode", mode(ctx, Kind.SIGN_IN))
        out.putStringArrayList("signInOpen", ArrayList(signIn.filter { it.open }.map { it.pkg }))
        out.putStringArrayList("signInStay", ArrayList(signIn.filter { !it.open }.map { it.pkg }))
        // The apps that can do it, with their site: package, host, name.
        out.putStringArrayList("signInApps", ArrayList(AppStore.all(ctx)
            .filter { it.notesSeen >= SIGN_IN_SINCE && PushListenerService.isInstalled(ctx, it.packageName) }
            .mapNotNull { r ->
                android.net.Uri.parse(r.startUrl).host?.lowercase()?.let { "${r.packageName}\n$it\n${r.label.replace('\n', ' ')}" }
            }))
    }
}

@Composable
internal fun OtherAppLinksScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopBar(stringResource(R.string.oal_title), onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KindChoices(OtherAppLinks.Kind.LINKS, stringResource(R.string.oal_intro))
            HorizontalDivider()
            Text(stringResource(R.string.oal_sign_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            KindChoices(OtherAppLinks.Kind.SIGN_IN, stringResource(R.string.oal_sign_intro))
            Text(stringResource(R.string.oal_mode_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
        }
    }
}

/** The general choice for one [kind], and the apps already decided about. */
@Composable
private fun KindChoices(kind: OtherAppLinks.Kind, intro: String) {
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf(OtherAppLinks.mode(ctx, kind)) }
    var apps by remember { mutableStateOf(OtherAppLinks.choices(ctx, kind)) }
    Text(intro, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.selectableGroup()) {
        for ((value, label) in listOf(
            OtherAppLinks.ASK to R.string.oal_mode_ask,
            OtherAppLinks.OPEN to R.string.oal_mode_open,
            OtherAppLinks.STAY to R.string.oal_mode_stay,
        )) {
            Row(
                Modifier.fillMaxWidth().wideRow().heightIn(min = 52.dp)
                    .selectable(selected = mode == value, role = Role.RadioButton) { mode = value; OtherAppLinks.setMode(ctx, kind, value) }.padding(horizontal = ROW_INSET),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = mode == value, onClick = null)
                Text(stringResource(label), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
    Text(stringResource(R.string.oal_apps), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
    if (apps.isEmpty()) {
        Text(stringResource(R.string.oal_apps_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    for (a in apps) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(a.label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(if (a.open) R.string.oal_app_open else R.string.oal_app_stay),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { OtherAppLinks.set(ctx, kind, a.pkg, a.label, !a.open); apps = OtherAppLinks.choices(ctx, kind) }) {
                Text(stringResource(R.string.oal_change))
            }
            IconButton(onClick = { OtherAppLinks.set(ctx, kind, a.pkg, null, null); apps = OtherAppLinks.choices(ctx, kind) }) {
                Icon(UiIcons.Delete, contentDescription = stringResource(R.string.oal_forget, a.label))
            }
        }
    }
}
