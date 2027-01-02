package net.wzmn.wrappli.manager

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfUpdateTest {
    @Test fun versionsCompareByNumber() {
        assertTrue(SelfUpdate.newer("0.1.10", "0.1.9"))
        assertTrue(SelfUpdate.newer("0.2", "0.1.10"))
        assertTrue(SelfUpdate.newer("1.0.1", "1.0"))
        assertFalse(SelfUpdate.newer("0.1.10", "0.1.10"))
        assertFalse(SelfUpdate.newer("0.1.9", "0.1.10"))
        assertFalse(SelfUpdate.newer("1.0", "1.0.0"))
    }

    @Test fun aReleaseComesAfterItsPreReleases() {
        assertTrue(SelfUpdate.newer("0.1.12", "0.1.12-beta.1"))
        assertFalse(SelfUpdate.newer("0.1.12-beta.1", "0.1.12"))
        assertTrue(SelfUpdate.newer("0.1.12-beta.2", "0.1.12-beta.1"))
        assertFalse(SelfUpdate.newer("0.1.12-beta.1", "0.1.12-beta.1"))
        assertTrue(SelfUpdate.newer("0.1.12-beta.1", "0.1.11"))
        assertFalse(SelfUpdate.newer("0.1.11", "0.1.12-beta.1"))
    }

    @Test fun ciBuildNumbersCompareCleanlyForBetaAndStable() {
        // Beta CI builds: v0.1.14-beta.1.40
        assertTrue(SelfUpdate.newer("0.1.14-beta.1.40", "0.1.14-beta.1"))
        assertTrue(SelfUpdate.newer("0.1.14-beta.1.41", "0.1.14-beta.1.40"))
        assertFalse(SelfUpdate.newer("0.1.14-beta.1.40", "0.1.14-beta.1.40"))
        assertTrue(SelfUpdate.newer("0.1.14", "0.1.14-beta.1.40"))
        // Stable CI builds: v0.1.14.41 (dot, not hyphen, so it is not read as a pre-release)
        assertTrue(SelfUpdate.newer("0.1.14.41", "0.1.14"))
        assertTrue(SelfUpdate.newer("0.1.14.41", "0.1.14-beta.1.40"))
        assertTrue(SelfUpdate.newer("0.1.14.42", "0.1.14.41"))
        assertFalse(SelfUpdate.newer("0.1.14.41", "0.1.14.41"))
        assertTrue(SelfUpdate.newer("0.1.15-beta.1.43", "0.1.14.42"))
        // Hyphenated stable suffix would be misread as pre-release (< 0.1.14)
        assertFalse(SelfUpdate.newer("0.1.14-40", "0.1.14"))
    }

    @Test fun storesTellAboutUpdatesThemselves() {
        assertTrue(SelfUpdate.isStore("dev.imranr.obtainium"))
        assertTrue(SelfUpdate.isStore("dev.imranr.obtainium.fdroid"))
        assertTrue(SelfUpdate.isStore("org.fdroid.fdroid"))
        assertFalse(SelfUpdate.isStore("com.android.packageinstaller"))
        assertFalse(SelfUpdate.isStore("org.fdroidish.app"))
        assertFalse(SelfUpdate.isStore(null))
    }

    @Test
    fun onlyTheFileForThisPhone() {
        val both = listOf("wrappli-android5.1.apk", "wrappli-android9.apk")
        assertTrue(SelfUpdate.apkFor(both, legacy = false) == "wrappli-android9.apk")
        assertTrue(SelfUpdate.apkFor(both, legacy = true) == "wrappli-android5.1.apk")
        assertTrue(SelfUpdate.apkFor(listOf("wrappli-android9.apk"), legacy = true) == null)
        assertTrue(SelfUpdate.apkFor(listOf("wrappli-android5.1.apk"), legacy = false) == null)
    }

    @Test
    fun preReleaseByItsName() {
        assertTrue(SelfUpdate.isPreRelease("0.1.14-beta.1.42"))
        assertFalse(SelfUpdate.isPreRelease("0.1.14.41"))
    }

    @Test fun onlyFDroidUsersAreAsked() {
        assertTrue(SelfUpdate.isFDroid("org.fdroid.fdroid"))
        assertTrue(SelfUpdate.isFDroid("org.fdroid.basic"))
        assertTrue(SelfUpdate.isFDroid("com.looker.droidify"))
        assertFalse(SelfUpdate.isFDroid("dev.imranr.obtainium"))
        assertFalse(SelfUpdate.isFDroid("com.android.packageinstaller"))
        assertFalse(SelfUpdate.isFDroid(null))
    }
}
