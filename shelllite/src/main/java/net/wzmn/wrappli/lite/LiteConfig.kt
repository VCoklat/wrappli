package net.wzmn.wrappli.lite

import android.content.Context
import android.net.Uri
import net.wzmn.wrappli.webmanifest.CssColor
import net.wzmn.wrappli.webmanifest.Json
import net.wzmn.wrappli.webmanifest.LinkHandler
import net.wzmn.wrappli.webmanifest.PlainHttp
import net.wzmn.wrappli.webmanifest.UserAgents

/**
 * The part of `assets/wrapp.json` this template honors. The manager writes the same file for both
 * templates; settings not read here (app lock, extensions, passwords…) do nothing in this one.
 */
class LiteConfig(json: Map<*, *>) {
    val startUrl: Uri = Uri.parse(json["startUrl"] as String)
    val themeColor: Int? = color(json["themeColor"])
    val backgroundColor: Int? = color(json["backgroundColor"])
    val desktop = json["desktop"] == true
    val userAgentMode = json["userAgentMode"] as? String ?: UserAgents.MODE_CHROME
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
    val linkHandlers: List<LinkHandler> = LinkHandler.fromJson(json["linkHandlers"])

    /** Hosts whose links this app opens: the start address's and the ones added to it. */
    val hosts: Set<String> = (listOf(startUrl.host.orEmpty()) + strings(json["extraHosts"]) + strings(json["userHosts"]))
        .map { bare(it) }.filter { it.isNotEmpty() }.toSet()

    fun isOwnHost(host: String?) = host != null && bare(host) in hosts

    private fun color(v: Any?): Int? = CssColor.parse(v as? String)?.takeUnless { CssColor.isTransparent(it) }

    private fun strings(v: Any?) = (v as? List<*>).orEmpty().filterIsInstance<String>()

    companion object {
        fun bare(host: String) = host.lowercase().removePrefix("www.")

        fun load(context: Context) =
            LiteConfig(context.assets.open("wrapp.json").use { Json.parseObject(it.readBytes().decodeToString()) })
    }
}
