package net.wzmn.wrappli.webmanifest

import org.junit.Assert.assertEquals
import org.junit.Test

class StartUrlsTest {
    @Test fun mainPageLosesEveryParameter() {
        assertEquals("https://www.pinterest.com/", StartUrls.clean("https://www.pinterest.com/?utm_source=homescreen_icon"))
        assertEquals("https://example.com/", StartUrls.clean("https://example.com/?source=pwa&lang=en"))
        assertEquals("https://example.com/#/home", StartUrls.clean("https://example.com/?a=1#/home"))
    }

    @Test fun otherPagesLoseOnlyTracking() {
        assertEquals("https://example.com/app?mode=pwa", StartUrls.clean("https://example.com/app?utm_source=pwa&mode=pwa&fbclid=x"))
        assertEquals("https://example.com/app", StartUrls.clean("https://example.com/app?utm_medium=a&UTM_campaign=b"))
        assertEquals("https://example.com/app?x=1#top", StartUrls.clean("https://example.com/app?x=1&gclid=2#top"))
    }

    @Test fun linksPassedOn() {
        assertEquals("https://example.com/?lang=en", StartUrls.withoutTracking("https://example.com/?lang=en&fbclid=x"))
        assertEquals("https://example.com/a#b", StartUrls.withoutTracking("https://example.com/a?utm_source=x&gclid=1#b"))
        assertEquals("https://www.instagram.com/reel/x/", StartUrls.withoutTracking("https://www.instagram.com/reel/x/?igsh=abc"))
        assertEquals("https://youtu.be/x?t=5", StartUrls.withoutTracking("https://youtu.be/x?si=abc&t=5"))
        for (same in listOf("https://example.com/?si=1", "https://example.com/in?utm_source=mail&signature=1", "https://example.com/in?token=1&utm_id=2", "https://example.com/a?b=%20&&c", "intent://x?utm_id=1"))
            assertEquals(same, StartUrls.withoutTracking(same))
    }

    @Test fun nothingToClean() {
        assertEquals("https://example.com/", StartUrls.clean("https://example.com/"))
        assertEquals("https://example.com/mail/u/0", StartUrls.clean("https://example.com/mail/u/0"))
    }

    @Test fun manifestStartIsCleaned() {
        val page = PageInfo(url = "https://www.pinterest.com/", title = "Pinterest", siteName = null, themeColor = null, links = emptyList(), manifestUrl = null)
        val m = WebManifestParser.parse("""{"start_url":"/?utm_source=homescreen_icon"}""", "https://www.pinterest.com/manifest.json", "https://www.pinterest.com/")
        assertEquals("https://www.pinterest.com/", SiteMetadataResolver.resolve(page, m).startUrl)
    }
}
