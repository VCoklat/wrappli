package net.wzmn.wrappli.shell

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import net.wzmn.wrappli.webmanifest.Json
import net.wzmn.wrappli.webmanifest.ShareTarget
import net.wzmn.wrappli.webmanifest.WebManifest

/**
 * What the site's manifest says the app can do besides showing pages:
 * - `shortcuts`: long-press actions on the launcher icon (dynamic shortcuts, so the template needs
 *   no package-specific XML). Nothing else is put there.
 * - `share_target`: the app shows up in Android's Share menu (the ShareTarget alias in the
 *   manifest, switched on here) and passes shared text to the site.
 * Applied whenever the app reads the manifest (see MetadataReporter).
 */
class SiteActions(private val context: Context) {
    private val prefs = context.getSharedPreferences("wrappli", Context.MODE_PRIVATE)

    /** Called on a worker thread, with the manifest just read (null: the site has none). */
    fun apply(manifest: WebManifest?, fetchIcon: (String) -> ByteArray?) {
        applyShortcuts(manifest, fetchIcon)
        applyShareTarget(manifest?.shareTarget?.takeIf { it.titleParam != null || it.textParam != null || it.urlParam != null })
        prefs.edit().putInt(KEY_VERSION, VERSION).apply()
    }

    /** Whether the manifest's actions were applied with this version of the app. */
    val upToDate: Boolean get() = prefs.getInt(KEY_VERSION, 0) == VERSION

    private fun applyShortcuts(manifest: WebManifest?, fetchIcon: (String) -> ByteArray?) {
        val sm = context.getSystemService(ShortcutManager::class.java) ?: return
        val site = manifest?.shortcuts.orEmpty().take(sm.maxShortcutCountPerActivity.coerceAtMost(4) - 1).mapIndexed { i, s ->
            val b = ShortcutInfo.Builder(context, "site-$i")
                .setShortLabel(s.shortName ?: s.name)
                .setLongLabel(s.name)
                .setRank(i)
                .setIntent(Intent(Intent.ACTION_VIEW, Uri.parse(s.url)).setClass(context, MainActivity::class.java))
            // The site's icon, else its first letter on the app's color (launchers show a grey
            // circle for a shortcut without an icon).
            val icon = s.icons.firstOrNull { it.decodable }?.let { ic -> fetchIcon(ic.url)?.let(::decode) }
            b.setIcon(icon?.let(Icon::createWithBitmap) ?: letterIcon(context, s.shortName ?: s.name))
            b.build()
        }
        val list = site + listOfNotNull(manageShortcut(context))
        try {
            if (list.isEmpty()) sm.removeAllDynamicShortcuts() else sm.dynamicShortcuts = list
        } catch (_: Exception) {
            // Rate limited or launcher refused; try again next time.
        }
    }

    private fun applyShareTarget(target: ShareTarget?) {
        prefs.edit().putString(KEY_SHARE, target?.let { toJson(it) }).apply()
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, SHARE_ALIAS),
            if (target != null) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    /** The saved share target, for an incoming share. */
    fun shareTarget(): ShareTarget? = prefs.getString(KEY_SHARE, null)?.let { s ->
        runCatching {
            val m = Json.parseObject(s)
            ShareTarget(
                action = m["action"] as String, method = m["method"] as String, enctype = m["enctype"] as String,
                titleParam = m["title"] as? String, textParam = m["text"] as? String, urlParam = m["url"] as? String,
                takesFiles = m["files"] == true,
            )
        }.getOrNull()
    }

    private fun toJson(t: ShareTarget) = Json.write(
        mapOf(
            "action" to t.action, "method" to t.method, "enctype" to t.enctype,
            "title" to t.titleParam, "text" to t.textParam, "url" to t.urlParam, "files" to t.takesFiles,
        ),
    )

    private fun decode(bytes: ByteArray): Bitmap? {
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val max = 192
        val s = minOf(1f, max.toFloat() / maxOf(b.width, b.height))
        return if (s < 1f) Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true) else b
    }

    companion object {
        const val MANAGE_ID = "manage"
        /** Opens MainActivity, which hands over to the manager (see MainActivity.ACTION_MANAGE_SELF). */
        const val ACTION_MANAGE_SELF = "net.wzmn.wrappli.shell.action.MANAGE_SELF"

        /** "Settings" in the icon's long-press menu (the app's settings in Wrappli); null when no manager built this app. */
        fun manageShortcut(context: Context): ShortcutInfo? {
            if (ShellConfig.load(context).managerPackage == null) return null
            return ShortcutInfo.Builder(context, MANAGE_ID)
                .setShortLabel(context.getString(R.string.app_settings))
                .setIcon(manageIcon(context))
                .setRank(100)
                .setIntent(Intent(ACTION_MANAGE_SELF).setClass(context, MainActivity::class.java))
                .build()
        }

        /** Adds or refreshes "Settings" (also for apps whose site sent no shortcuts). */
        fun ensureManageShortcut(context: Context) {
            val sm = context.getSystemService(ShortcutManager::class.java) ?: return
            val s = manageShortcut(context) ?: return
            runCatching { sm.addDynamicShortcuts(listOf(s)) }
        }

        // Shortcut icons are handed over as pictures, never as resources: Android looks a
        // resource icon up by name in the app's package, and the generated app's resources keep
        // the template's package name, so the lookup fails and launchers show a grey circle.

        /** A grey gear on white, as an adaptive icon. */
        private fun manageIcon(context: Context): Icon {
            val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            c.drawColor(0xffffffff.toInt())
            context.getDrawable(R.drawable.ic_shortcut_gear)?.let { d ->
                val side = (ICON_PX * 0.42f).toInt(); val o = (ICON_PX - side) / 2
                d.setBounds(o, o, o + side, o + side); d.draw(c)
            }
            return Icon.createWithAdaptiveBitmap(bmp)
        }

        /** The label's first letter, white on the app's color, as an adaptive icon. */
        private fun letterIcon(context: Context, label: String): Icon {
            val config = ShellConfig.load(context)
            val bg = (config.themeColor ?: config.backgroundColor ?: 0xff607d8b.toInt()) or 0xff000000.toInt()
            val light = ((bg shr 16 and 0xff) * 299 + (bg shr 8 and 0xff) * 587 + (bg and 0xff) * 114) / 1000 > 160
            val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            c.drawColor(bg)
            val letter = label.trim().firstOrNull()?.uppercase() ?: "•"
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = if (light) 0xde000000.toInt() else 0xffffffff.toInt()
                textSize = ICON_PX * 0.3f
                textAlign = android.graphics.Paint.Align.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            val y = ICON_PX / 2f - (p.descent() + p.ascent()) / 2
            c.drawText(letter, ICON_PX / 2f, y, p)
            return Icon.createWithAdaptiveBitmap(bmp)
        }

        /** Adaptive icon size: 108dp at xxxhdpi. */
        private const val ICON_PX = 432

        const val SHARE_ALIAS = "net.wzmn.wrappli.shell.ShareTarget"
        private const val KEY_SHARE = "shareTarget"
        private const val KEY_VERSION = "siteActionsVersion"
        /** Bump to make every app re-read its manifest's actions after an update. */
        private const val VERSION = 2
    }
}
