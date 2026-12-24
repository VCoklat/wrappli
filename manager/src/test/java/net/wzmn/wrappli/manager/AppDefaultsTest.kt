package net.wzmn.wrappli.manager

import org.junit.Assert.assertEquals
import org.junit.Test

/** Applying default settings to an app changes only the settings of the lines chosen, nothing about the app itself. */
class AppDefaultsTest {
    private fun record(pkg: String) = AppRecord(
        packageName = pkg, label = "App", startUrl = "https://example.com/", scope = "https://example.com/", display = "standalone",
        themeColor = 0xff112233.toInt(), backgroundColor = null, iconMaskable = false, versionCode = 3, needsMetadata = false,
        site = SiteSnapshot(null, null, null, null), createdAt = 1, updatedAt = 2,
    )

    private val defaults = AppDefaults.Defaults(
        record("defaults").copy(headerShown = false, headerTap = true, fullScreen = true, keepNavigationBar = false, darkenSites = true, blockAds = null),
        emptySet(),
    )

    @Test fun onlyTheChosenLines() {
        val app = record("net.wzmn.wrappli.com.example.habcdef").copy(headerShown = true, blockAds = true, readerAlways = true)
        val out = AppDefaults.applyTo(app, defaults, listOf("menu", "bars", "blockAds"))
        assertEquals(false, out.headerShown)
        assertEquals(true, out.headerTap)
        assertEquals(true, out.fullScreen)
        // Not chosen: kept.
        assertEquals(false, out.darkenSites)
        assertEquals(true, out.readerAlways)
        // Left to Wrappli's ad blocking in the defaults: the app's own choice stays.
        assertEquals(true, out.blockAds)
        // The app itself untouched.
        assertEquals(app.packageName, out.packageName)
        assertEquals(app.startUrl, out.startUrl)
        assertEquals(app.themeColor, out.themeColor)
        assertEquals(app.versionCode, out.versionCode)
    }

    @Test fun permissionsOnlyTheChangedKinds() {
        val was = AppDefaults.Defaults(record("defaults").copy(blockedPermissions = setOf("location")), emptySet())
        val now = AppDefaults.Defaults(record("defaults").copy(blockedPermissions = setOf("camera")), emptySet())
        val app = record("p").copy(blockedPermissions = setOf("location", "notifications"))
        // The changes: camera blocked, location allowed; the app's own notifications block stays.
        assertEquals(setOf("camera", "notifications"), AppDefaults.applyTo(app, now, listOf("blockedPermissions"), was).blockedPermissions)
        // The reset: exactly the defaults.
        assertEquals(setOf("camera"), AppDefaults.applyTo(app, now, listOf("blockedPermissions")).blockedPermissions)
    }

    @Test fun forkSettingsAreDefaultsToo() {
        val d = AppDefaults.Defaults(record("defaults").copy(saver = false, fpsLimit = 24, offlineMode = true), emptySet())
        val out = AppDefaults.applyTo(record("p"), d, listOf("saver", "fpsLimit", "offlineMode"))
        assertEquals(false, out.saver)
        assertEquals(24, out.fpsLimit)
        assertEquals(true, out.offlineMode)
    }

    /** Records saved before beta.6 counted this fork's own notes as 78 to 80, numbers that now mean other things. */
    @Test fun oldForkRecordsAreNotTakenForNewerOnes() {
        val old = AppStore.toJson(record("p").copy(notesSeen = 80))
        val json = { m: Map<String, Any?> -> net.wzmn.wrappli.webmanifest.Json.parseObject(net.wzmn.wrappli.webmanifest.Json.write(m)) }
        assertEquals(77, AppStore.fromJson(json(old - "screen2")).notesSeen)
        assertEquals(80, AppStore.fromJson(json(old)).notesSeen)
        // And 88 to 90 before beta.7.
        val beta6 = AppStore.toJson(record("p").copy(notesSeen = 90))
        assertEquals(87, AppStore.fromJson(json(beta6 - "notes3")).notesSeen)
        assertEquals(90, AppStore.fromJson(json(beta6)).notesSeen)
    }

    @Test fun everyRecordKeyOfALineExists() {
        val keys = AppStore.toJson(record("x")).keys
        for ((line, ks) in AppDefaults.GROUPS) for (k in ks) assert(k in keys) { "$line: $k is not a record key" }
    }
}
