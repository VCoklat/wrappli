package net.wzmn.wrappli.lite

import android.content.Context
import android.net.Uri
import net.wzmn.wrappli.webmanifest.CssColor
import net.wzmn.wrappli.webmanifest.Json
import net.wzmn.wrappli.webmanifest.LinkHandler
import net.wzmn.wrappli.webmanifest.PlainHttp
import net.wzmn.wrappli.webmanifest.UserAgents

/**
 * The part of `assets/wrapp.json` this template honors, merged with live config updates sent by
 * Wrappli Manager through [LiteLink]. Settings not read here (app lock, extensions, passwords…)
 * do nothing in this template.
 */
class LiteConfig(json: Map<*, *>) {
    val startUrl: Uri = Uri.parse(json["startUrl"] as String)
    val themeColor: Int? = color(json["themeColor"])
    val backgroundColor: Int? = color(json["backgroundColor"])
    val managerPackage: String? = (json["managerPackage"] as? String)?.takeIf { it.isNotBlank() }
    val managerCertSha256: String? = (json["managerCertSha256"] as? String)?.takeIf { it.isNotBlank() }
    val desktop = json["desktop"] == true
    val userAgentMode = UserAgents.modeFor(json["userAgentMode"] as? String ?: UserAgents.MODE_CHROME, (json["startUrl"] as? String)?.let { android.net.Uri.parse(it).host })
    val userAgentCustom = (json["userAgentCustom"] as? String)?.takeIf { it.isNotBlank() && it.length < 1024 && it.none { c -> c < ' ' } }
    val plainHttp = PlainHttp.fromJson(json)
    val fullScreen = json["fullScreen"] == true
    val keepNavigationBar = json["keepNavigationBar"] == true
    /** How a full-screen video turns the screen: "video" by its shape, "landscape", "tilt" with the phone, "phone" by its setting. */
    val videoTurn = json["videoTurn"] as? String ?: "video"
    val blockAds = json["blockAds"] != false
    val pullRefresh = json["pullAction"] != "none"
    val otherSitesBrowser = json["otherSitesBrowser"] == true
    val incognito = json["incognito"] == true
    val localFile = json["localFile"] == true
    val darkenSites = json["darkenSites"] == true
    val saver = json["saver"] != false
    val siteTweaks = json["siteTweaks"] != false
    val blockFonts = json["blockFonts"] == true
    val blockHeavyScripts = json["blockHeavyScripts"] == true
    val offlineCopy = json["offlineCopy"] != false
    val offlineOnly = json["offlineOnly"] == true
    val linkHandlers: List<LinkHandler> = LinkHandler.fromJson(json["linkHandlers"])

    /** Hosts whose links this app opens: the start address's and the ones added to it. */
    val hosts: Set<String> = (listOf(startUrl.host.orEmpty()) + strings(json["extraHosts"]) + strings(json["userHosts"]))
        .map { bare(it) }.filter { it.isNotEmpty() }.toSet()

    fun isOwnHost(host: String?) = host != null && bare(host) in hosts

    private fun color(v: Any?): Int? = CssColor.parse(v as? String)?.takeUnless { CssColor.isTransparent(it) }

    private fun strings(v: Any?) = (v as? List<*>).orEmpty().filterIsInstance<String>()

    companion object {
        private const val PREFS = "wrappli_lite"
        private const val KEY_LIVE = "live_config"
        private const val KEY_BASE_VERSION = "live_base_version"

        private val LIVE_KEYS = setOf(
            "themeColor", "desktop", "userAgentMode", "userAgentCustom", "fullScreen", "keepNavigationBar",
            "videoTurn", "blockAds", "pullAction", "otherSitesBrowser", "incognito", "darkenSites",
            "saver", "siteTweaks", "blockFonts", "blockHeavyScripts", "offlineCopy", "offlineOnly",
        )

        fun bare(host: String) = host.lowercase().removePrefix("www.")

        fun load(context: Context): LiteConfig {
            val base = LinkedHashMap<String, Any?>(
                context.assets.open("wrapp.json").use { Json.parseObject(it.readBytes().decodeToString()) },
            )
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val appVersion = appVersionCode(context)
            if (prefs.getLong(KEY_BASE_VERSION, -1L) == appVersion) {
                prefs.getString(KEY_LIVE, null)?.let { raw ->
                    runCatching { Json.parseObject(raw) }.getOrNull()?.forEach { (k, v) ->
                        if (k in LIVE_KEYS) base[k] = v
                    }
                }
            }
            return LiteConfig(base)
        }

        fun saveLive(context: Context, liveJson: String): Boolean {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val appVersion = appVersionCode(context)
            if (prefs.getLong(KEY_BASE_VERSION, -1L) == appVersion && prefs.getString(KEY_LIVE, null) == liveJson) {
                return false
            }
            prefs.edit().putLong(KEY_BASE_VERSION, appVersion).putString(KEY_LIVE, liveJson).apply()
            return true
        }

        @Suppress("DEPRECATION")
        private fun appVersionCode(context: Context): Long = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        }.getOrDefault(0L)
    }
}
