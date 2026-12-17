package net.wzmn.wrappli.manager

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** One found in a store. [id]: Chrome's, null from Firefox's store. [refused]: its manifest says it cannot work in the apps. */
class StoreExtension(val page: String, val id: String?, val name: String, val description: String, val icon: String?, val rating: Double, val users: Long, val refused: Boolean)

/** Searches Firefox's store, through its public API. Without words: the popular ones. */
object ExtensionSearch {
    fun find(words: String): List<StoreExtension> = firefox(words)

    private fun firefox(words: String): List<StoreExtension> {
        val lang = Locale.getDefault().language.let { if (it == "iw") "he" else it }
        val list = JSONObject(get("https://addons.mozilla.org/api/v5/addons/search/?type=extension&page_size=25&sort=${if (words.isEmpty()) "users" else "relevance"}&q=${Uri.encode(words)}").decodeToString()).getJSONArray("results")
        fun text(o: JSONObject?): String = o?.let { t -> listOf(lang, t.optString("_default"), "en-US").firstNotNullOfOrNull { k -> t.optString(k).takeIf { it.isNotEmpty() && it != "null" } } }.orEmpty()
        return (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            StoreExtension("https://addons.mozilla.org/firefox/addon/${o.getString("slug")}/", null, text(o.optJSONObject("name")), text(o.optJSONObject("summary")), o.optString("icon_url").takeIf { it.startsWith("https://") },
                o.optJSONObject("ratings")?.optDouble("average") ?: 0.0, o.optLong("average_daily_users"), false)
        }
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readNBytes(8 * 1024 * 1024) }
        } finally { c.disconnect() }
    }

    private val icons = android.util.LruCache<String, Bitmap>(80)

    fun icon(url: String): Bitmap? = icons.get(url) ?: runCatching { get(url).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()?.also { icons.put(url, it) }
}

@Composable
internal fun ExtensionSearchPage(m: ExtensionsModel, have: Set<String>, app: AppRecord?, onBack: () -> Unit) {
    val focus = LocalFocusManager.current
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    SettingsFrame(stringResource(R.string.ext_search), onBack = onBack) {
        OutlinedTextField(
            m.query, { m.query = it }, singleLine = true, modifier = Modifier.fillMaxWidth().remoteLeavesField(),
            placeholder = { Text(stringResource(R.string.ext_search_hint)) },
            keyboardOptions = remoteKeyboard(KeyboardOptions(imeAction = ImeAction.Search)),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); m.find() }),
        )
        if (m.asking) LinearProgressIndicator(Modifier.fillMaxWidth())
        m.searchError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val results = m.results
        if (results != null && !m.asking) {
            if (results.isEmpty()) Text(stringResource(R.string.ext_search_none), style = MaterialTheme.typography.bodyLarge)
            else Text(stringResource(if (results.first().id != null) R.string.ext_from_chrome else R.string.ext_from_firefox), style = MaterialTheme.typography.bodySmall, color = dim)
        }
        for (e in results.orEmpty()) {
            val added = e.id != null && e.id in have
            Row(
                Modifier.fillMaxWidth().wideRow().clickable(enabled = !e.refused) { focus.clearFocus(); if (added) { m.searching = false; m.open = e.id } else m.offerUrl(e.page, app?.packageName) }
                    .alpha(if (e.refused) .5f else 1f).padding(horizontal = ROW_INSET, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val icon by produceState<Bitmap?>(null, e.icon) { value = e.icon?.let { withContext(Dispatchers.IO) { ExtensionSearch.icon(it) } } }
                icon?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.size(40.dp)) } ?: Spacer(Modifier.size(40.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val users = android.icu.text.CompactDecimalFormat.getInstance(Locale.getDefault(), android.icu.text.CompactDecimalFormat.CompactStyle.SHORT).format(e.users)
                    Text(listOfNotNull(if (e.rating > 0) "★ %.1f".format(e.rating) else null, if (e.users > 0) stringResource(R.string.ext_users, users) else null).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = dim)
                    if (e.description.isNotEmpty()) Text(e.description, style = MaterialTheme.typography.bodySmall, color = dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (added) Text(stringResource(R.string.ext_added), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    if (e.refused) Text(stringResource(R.string.ext_unsupported), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
