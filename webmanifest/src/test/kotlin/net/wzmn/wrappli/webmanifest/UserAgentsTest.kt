package net.wzmn.wrappli.webmanifest

import org.junit.Assert.assertEquals
import org.junit.Test

class UserAgentsTest {
    @Test fun dropsWebViewMarkers() {
        val wv = "Mozilla/5.0 (Linux; Android 15; Pixel 7 Build/AP4A.250205.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/143.0.7499.146 Mobile Safari/537.36"
        assertEquals(
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36",
            UserAgents.chromeLike(wv),
        )
        assertEquals("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36", UserAgents.computerLike(wv))
    }

    @Test fun goodnotesGetsAComputersChrome() {
        assertEquals(UserAgents.MODE_COMPUTER, UserAgents.modeFor(UserAgents.MODE_CHROME, "web.goodnotes.com"))
        assertEquals(UserAgents.MODE_COMPUTER, UserAgents.modeFor(UserAgents.MODE_CHROME, "www.tiktok.com"))
        assertEquals(UserAgents.MODE_CHROME, UserAgents.modeFor(UserAgents.MODE_CHROME, "notgoodnotes.com"))
        assertEquals(UserAgents.MODE_CUSTOM, UserAgents.modeFor(UserAgents.MODE_CUSTOM, "web.goodnotes.com"))
        assertEquals(UserAgents.MODE_CHROME, UserAgents.modeFor(UserAgents.MODE_CHROME, null))
    }
}

class PageNameTest {
    @Test fun siteNameBeforeTitle() {
        val page = HtmlPageReader.read(
            """<html><head><title>Newest Questions - Stack Overflow</title><meta property="og:site_name" content="Stack Overflow"></head></html>""",
            "https://stackoverflow.com/questions",
        )
        assertEquals("Stack Overflow", page.siteName)
        assertEquals("Stack Overflow", SiteMetadataResolver.resolve(page, null).label)
    }

    @Test fun cloudflareCheckIsBlocked() {
        val page = HtmlPageReader.read(
            """<html><head><title>Just a moment...</title></head><body><script src="/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1"></script></body></html>""",
            "https://stackoverflow.com/",
        )
        org.junit.Assert.assertTrue(page.blocked)
    }

    /** Yahoo's sign-in form is called "challenge-form", like Cloudflare's older check. */
    @Test fun signInFormIsNotABotCheck() {
        val yahoo = HtmlPageReader.read(
            """<html><head><title>Sign in | Yahoo</title></head><body><form id="challenge-form" method="post"><input name="username" autocomplete="username"></form></body></html>""",
            "https://login.yahoo.com/",
        )
        org.junit.Assert.assertFalse(yahoo.blocked)
        org.junit.Assert.assertTrue(yahoo.signIn)
        // Yahoo as it is: no autocomplete hint on its username field.
        org.junit.Assert.assertTrue(HtmlPageReader.read("""<form id="challenge-form"><input id="username" type="text" name="username" value=""></form>""", "https://login.yahoo.com/").signIn)
        val cloudflare = HtmlPageReader.read(
            """<html><head><title>Checking</title></head><body><form id="challenge-form" action="/?__cf_chl_jschl_tk__=x" method="POST"></form></body></html>""",
            "https://example.com/",
        )
        org.junit.Assert.assertTrue(cloudflare.blocked)
        org.junit.Assert.assertFalse(cloudflare.signIn)
    }

    @Test fun radwareCheckIsBlockedByItsTitle() {
        val page = HtmlPageReader.read(
            """<html><head><title>Radware Bot Manager Captcha</title><script>window.SSJSInternal = 1;</script></head><body></body></html>""",
            "https://validate.perfdrive.com/x/",
        )
        org.junit.Assert.assertTrue(page.blocked)
        org.junit.Assert.assertFalse(HtmlPageReader.read("<html><head><title>Just a site</title></head></html>", "https://example.com/").blocked)
    }
}
