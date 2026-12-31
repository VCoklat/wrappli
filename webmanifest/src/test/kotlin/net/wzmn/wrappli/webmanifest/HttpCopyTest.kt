package net.wzmn.wrappli.webmanifest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpCopyTest {
    private val at = HttpCopy.time("Thu, 24 Dec 2026 09:00:00 GMT")!!
    private val none = emptyMap<String, String>()
    private fun min(n: Int) = n * 60_000L

    private fun fresh(headers: Map<String, String>, after: Long, page: Boolean = false, reload: Boolean = false, request: Map<String, String> = none, vary: Map<String, String> = none) =
        HttpCopy(headers, at, vary).fresh(at + after, page, reload, request)

    @Test fun maxAgeCounts() {
        val h = mapOf("Cache-Control" to "public, max-age=600")
        assertTrue(fresh(h, min(9)))
        assertFalse(fresh(h, min(10)))
        // Said by the site itself: also for a page.
        assertTrue(fresh(h, min(9), page = true))
    }

    @Test fun ageAndDateShortenIt() {
        assertFalse(fresh(mapOf("Cache-Control" to "max-age=600", "Age" to "590"), 11_000))
        assertTrue(fresh(mapOf("Cache-Control" to "max-age=600", "Age" to "590"), 9_000))
        assertFalse(fresh(mapOf("Cache-Control" to "max-age=600", "Date" to "Thu, 24 Dec 2026 08:55:00 GMT"), min(6)))
        // A server whose clock runs ahead does not make the copy last longer.
        assertFalse(fresh(mapOf("Cache-Control" to "max-age=600", "Date" to "Thu, 24 Dec 2026 10:00:00 GMT"), min(11)))
    }

    @Test fun noCacheAndNoStoreAreAlwaysAsked() {
        assertFalse(fresh(mapOf("Cache-Control" to "no-cache"), 1))
        assertFalse(fresh(mapOf("Cache-Control" to "no-store, max-age=600"), 1))
        assertFalse(fresh(mapOf("Cache-Control" to "max-age=0, must-revalidate"), 1))
    }

    @Test fun expires() {
        val h = mapOf("Date" to "Thu, 24 Dec 2026 09:00:00 GMT", "Expires" to "Thu, 24 Dec 2026 09:30:00 GMT")
        assertTrue(fresh(h, min(29)))
        assertFalse(fresh(h, min(31)))
        assertFalse(fresh(h + ("Expires" to "0"), 1))
    }

    @Test fun aGuessForFilesOnly() {
        val h = mapOf("Date" to "Thu, 24 Dec 2026 09:00:00 GMT", "Last-Modified" to "Mon, 14 Dec 2026 09:00:00 GMT") // 10 days old: a day
        assertTrue(fresh(h, HttpCopy.DAY_MS - 1))
        assertFalse(fresh(h, HttpCopy.DAY_MS + 1))
        assertFalse(fresh(h, 1, page = true))
        // Years old: still a day at most.
        assertFalse(fresh(h + ("Last-Modified" to "Mon, 14 Dec 2020 09:00:00 GMT"), HttpCopy.DAY_MS + 1))
        assertFalse(fresh(none, 1))
    }

    @Test fun reloadAsksExceptForImmutable() {
        assertFalse(fresh(mapOf("Cache-Control" to "max-age=600"), 1, reload = true))
        assertTrue(fresh(mapOf("Cache-Control" to "max-age=31536000, immutable"), min(60), reload = true))
    }

    @Test fun aClockSetBackAsks() = assertFalse(fresh(mapOf("Cache-Control" to "max-age=600"), -5_000))

    @Test fun varyComparesWhatWasAsked() {
        val h = mapOf("Cache-Control" to "max-age=600", "Vary" to "Accept, Accept-Encoding")
        val picture = mapOf("accept" to "image/avif,image/webp")
        val kept = HttpCopy.varyOf(h["Vary"], picture)
        assertEquals(mapOf("accept" to "image/avif,image/webp"), kept)
        assertTrue(fresh(h, 1, request = mapOf("Accept" to "image/avif,image/webp"), vary = kept))
        assertFalse(fresh(h, 1, request = mapOf("Accept" to "text/html"), vary = kept))
        assertTrue(HttpCopy(h + ("ETag" to "\"a\""), at, kept).conditions(mapOf("Accept" to "text/html")).isEmpty())
        assertFalse(fresh(h + ("Vary" to "*"), 1))
    }

    @Test fun whatDependsOnTheVisitorIsAsked() {
        assertFalse(fresh(mapOf("Cache-Control" to "max-age=600", "Vary" to "Cookie"), 1))
        assertFalse(fresh(mapOf("Cache-Control" to "max-age=600"), 1, request = mapOf("Authorization" to "Bearer x")))
        // Asked with the copy's own mark, so an unchanged page costs no download.
        val copy = HttpCopy(mapOf("Vary" to "Cookie", "ETag" to "\"a\""), at)
        assertEquals(mapOf("If-None-Match" to "\"a\""), copy.conditions(none))
    }

    @Test fun aPageThatAsksAnewIsHeard() {
        val h = mapOf("Cache-Control" to "max-age=600")
        assertFalse(fresh(h, 1, request = mapOf("Cache-Control" to "no-cache")))
        assertFalse(fresh(h, 1, request = mapOf("Pragma" to "no-cache")))
        assertTrue(fresh(h, 1, request = mapOf("Accept" to "*/*")))
    }

    @Test fun conditions() {
        val copy = HttpCopy(mapOf("etag" to "W/\"5\"", "last-modified" to "Mon, 14 Dec 2026 09:00:00 GMT"), at)
        assertEquals(mapOf("If-None-Match" to "W/\"5\"", "If-Modified-Since" to "Mon, 14 Dec 2026 09:00:00 GMT"), copy.conditions(none))
        assertTrue(HttpCopy(none, at).conditions(none).isEmpty())
    }

    @Test fun refreshedTakesTheNewLifetime() {
        val kept = mapOf("ETag" to "\"a\"", "Cache-Control" to "max-age=60", "Age" to "50", "Access-Control-Allow-Origin" to "*")
        val now = HttpCopy.refreshed(kept, mapOf("Cache-Control" to "max-age=600", "Date" to "Thu, 24 Dec 2026 09:00:00 GMT", "Content-Length" to "0"))
        assertEquals("max-age=600", now["cache-control"])
        assertEquals("*", now["access-control-allow-origin"])
        assertEquals("\"a\"", now["etag"])
        assertNull(now["age"])
        assertNull(now["content-length"])
    }

    @Test fun dates() {
        assertNull(HttpCopy.time("0"))
        assertNull(HttpCopy.time(null))
        assertEquals(0L, HttpCopy.time("Thu, 01 Jan 1970 00:00:00 GMT"))
    }

    @Test fun staleWhileRevalidateForAssetsOnly() {
        val h = mapOf("Cache-Control" to "public, max-age=60, stale-while-revalidate=300")
        val copy = HttpCopy(h, at)
        // Still fresh -> not SWR yet (fresh() handles it).
        assertTrue(copy.fresh(at + 30_000, page = false, reload = false, request = none))
        assertFalse(copy.staleWhileRevalidate(at + 30_000, page = false, reload = false, request = none))
        // Past max-age, within SWR window -> allowed for subresource, never for main page or reload.
        assertTrue(copy.staleWhileRevalidate(at + 120_000, page = false, reload = false, request = none))
        assertFalse(copy.staleWhileRevalidate(at + 120_000, page = true, reload = false, request = none))
        assertFalse(copy.staleWhileRevalidate(at + 120_000, page = false, reload = true, request = none))
        // Past SWR window -> expired.
        assertFalse(copy.staleWhileRevalidate(at + 361_000, page = false, reload = false, request = none))
        // Private / Vary: Cookie / Authorization -> never SWR.
        assertFalse(HttpCopy(mapOf("Cache-Control" to "private, max-age=60, stale-while-revalidate=300"), at)
            .staleWhileRevalidate(at + 120_000, page = false, reload = false, request = none))
        assertFalse(HttpCopy(h + ("Vary" to "Cookie"), at)
            .staleWhileRevalidate(at + 120_000, page = false, reload = false, request = none))
        assertFalse(copy.staleWhileRevalidate(at + 120_000, page = false, reload = false, request = mapOf("Authorization" to "Bearer x")))
    }

    @Test fun oldPicturesOnASlowLine() {
        val day = 86_400_000L
        val copy = HttpCopy(mapOf("Cache-Control" to "public, max-age=60"), at)
        assertTrue(copy.goodEnough(at + 3 * day, reload = false, request = none))
        assertFalse(copy.goodEnough(at + 3 * day, reload = true, request = none))
        assertFalse(copy.goodEnough(at + 31 * day, reload = false, request = none))
        assertFalse(copy.goodEnough(at + day, reload = false, request = mapOf("Authorization" to "Bearer x")))
        for (c in listOf("private, max-age=60", "no-cache", "no-store"))
            assertFalse(HttpCopy(mapOf("Cache-Control" to c), at).goodEnough(at + day, reload = false, request = none))
        assertFalse(HttpCopy(mapOf("Vary" to "Cookie"), at).goodEnough(at + day, reload = false, request = none))
    }
}
