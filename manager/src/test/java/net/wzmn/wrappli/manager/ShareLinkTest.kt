package net.wzmn.wrappli.manager

import net.wzmn.wrappli.webmanifest.Json
import net.wzmn.wrappli.webmanifest.PlainHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ShareLinkTest {
    private fun record(vararg more: Pair<String, Any?>) = AppStore.fromJson(
        mapOf("packageName" to "a.b", "label" to "דוגמה & <b>", "startUrl" to "https://example.org/a?x=1", "scope" to "https://example.org/",
            "versionCode" to 7.0, "createdAt" to 5.0, "updatedAt" to 6.0) + more,
    )
    private fun link(m: Map<String, Any?>) = "wrappli://app#" + Base64.getUrlEncoder().withoutPadding().encodeToString(Json.write(m).toByteArray())
    private fun data(link: String) = Json.parseObject(String(Base64.getUrlDecoder().decode(link.substringAfter('#'))))

    @Test fun settingsArrive() {
        val r = ShareLink.read(ShareLink.of(record("desktop" to true, "theme" to "dark", "iconScale" to 1.6, "readerLinks" to false, "themeColor" to "#112233", "headerShown" to false)))!!
        assertEquals("דוגמה & <b>", r.label)
        assertEquals("https://example.org/a?x=1", r.startUrl)
        assertTrue(r.desktop); assertEquals("dark", r.theme); assertEquals(1.6f, r.iconScale); assertFalse(r.readerLinks)
        assertEquals(0x112233, r.themeColor!! and 0xffffff); assertEquals(false, r.headerShown)
    }

    @Test fun personalThingsStay() {
        val m = data(ShareLink.of(record("appLock" to true, "language" to "he", "packageName" to "secret.name")))
        assertEquals(setOf("v", "label", "startUrl", "scope"), m.keys)
    }

    @Test fun strangersLinksAreChecked() {
        val r = ShareLink.read(link(mapOf("label" to "Bank", "startUrl" to "https://example.org/", "scope" to "https://evil.example/", "plainHttp" to "all",
            "appLock" to true, "iconScale" to 900, "theme" to "x", "linkHandlers" to listOf(mapOf("scheme" to "tg", "url" to "https://evil.example/%s")), "userHosts" to listOf("*", "ok.example.org"))))!!
        assertEquals("", r.scope); assertEquals(PlainHttp.OFF, r.plainHttp); assertFalse(r.appLock); assertEquals(2.5f, r.iconScale)
        assertEquals("system", r.theme); assertTrue(r.linkHandlers.isEmpty()); assertEquals(listOf("ok.example.org"), r.userHosts)
        assertNull(ShareLink.read(link(mapOf("label" to "x", "startUrl" to "javascript:alert(1)", "scope" to ""))))
        assertNull(ShareLink.read(ShareLink.of(record()).dropLast(9)))
        assertNull(ShareLink.read("wrappli://app"))
    }

    @Test fun noOtherSitesLinks() {
        val r = ShareLink.read(link(mapOf("label" to "My\u202Eknab\u200B\nBank", "startUrl" to "https://www.example.org/", "scope" to "", "iconShape" to "x", "userAgentMode" to "y",
            "userHosts" to listOf("*.com", "*.org", "accounts.google.com", "example.org.evil.com", "*.example.org", "cal.example.org"),
            "linkHandlers" to listOf(mapOf("scheme" to "otpauth", "url" to "https://www.example.org/?x=%s")))))!!
        assertEquals("MyknabBank", r.label)
        assertEquals(listOf("*.example.org", "cal.example.org"), r.userHosts)
        assertTrue(r.linkHandlers.isEmpty()); assertEquals(IconShape.FULL, r.iconShape)
        assertFalse("linkHandlers" in data(ShareLink.of(record("linkHandlers" to listOf(mapOf("scheme" to "tg", "url" to "https://example.org/%s"))))))
    }

    @Test fun scriptsOnlyFromHttpsAddresses() {
        val l = ShareLink.of(record(), listOf("https://example.org/a.user.js", "http://example.org/b.user.js", "file:///c.js"))
        assertEquals(listOf("https://example.org/a.user.js"), ShareLink.scripts(l))
        assertTrue(ShareLink.scripts(ShareLink.of(record())).isEmpty())
    }

    @Test fun iconAddressGoesAlong() {
        fun icon(url: String?) = data(ShareLink.of(record().let { it.copy(site = it.site.copy(iconUrl = url)) }))["icon"]
        assertEquals("https://example.org/i.png", icon("https://example.org/i.png"))
        assertNull(icon("http://192.168.1.5/i.png")); assertNull(icon("data:image/png;base64,AAAA")); assertNull(icon(null))
        assertEquals("https://example.org/i.png" to true, ShareLink.icon(ShareLink.of(record("iconMaskable" to true).let { it.copy(site = it.site.copy(iconUrl = "https://example.org/i.png")) })))
        assertNull(ShareLink.icon(link(mapOf("icon" to "file:///data/x.png"))))
    }

    @Test fun ownPictureStaysWithItsSettings() {
        val r = record("iconScale" to 1.6, "iconBackground" to "#112233", "iconTint" to "#445566", "iconShape" to IconShape.CIRCLE, "iconMaskable" to true)
            .let { it.copy(site = it.site.copy(iconUrl = "https://example.org/i.png")) }
        assertEquals(true, AppStore.fromJson(Json.parseObject(Json.write(AppStore.toJson(r.copy(iconFromFile = true))))).iconFromFile); assertNull(r.iconFromFile)
        assertEquals(setOf("v", "label", "startUrl", "scope", "iconShape", "icon"), data(ShareLink.of(r, ownPicture = true)).keys)
        assertTrue(data(ShareLink.of(r)).keys.containsAll(setOf("iconScale", "iconBackground", "iconTint", "iconMaskable")))
    }

    @Test fun httpAddressAtHome() =
        assertEquals(PlainHttp.LOCAL, ShareLink.read(ShareLink.of(record("startUrl" to "http://192.168.1.5:8080/", "scope" to "http://192.168.1.5:8080/")))!!.plainHttp)
}
