package net.wzmn.wrappli.webmanifest

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The file that apps map says the same as the lists it was made from. */
class AdRulesTest {
    private val lists = """
        ||doubleclick.net^
        ||tracker.example^${'$'}third-party
        ||own.example^${'$'}~third-party
        ||news.example/ads/*
        ||news.example^*/pixel?
        ||shop.example|
        ||port.example:8443/x
        @@||doubleclick.net/allowed^
        @@||cdn.example/lib^${'$'}domain=site.co.id
        /banner-ad.
        /ads/*/top^
        |https://promo.
        -sponsor-^${'$'}domain=blog.example|~a.blog.example
        .swf|
        &adunit=
        ||onlyon.example^${'$'}domain=site.co.id|~sub.site.co.id
        @@||trusted.example^${'$'}document
        @@||plain.example^${'$'}elemhide
        @@||own-style.example^${'$'}generichide
        ##.ad-box
        ###sidebar-ad
        ##.pop:style(position: static !important)
        #@#.never
        ##.never
        ~other.example##.not-there
        site.co.id##.local-ad
        site.co.id,~sub.site.co.id##.not-on-sub
        site.co.id##body:style(overflow: auto !important)
        site.co.id#@#.ad-box
        blog.example##.never
    """.trimIndent()
    private val filters = AdFilters.parse(lists)
    private val rules = rules(lists)

    private fun file(text: String, known: (String) -> Boolean = { false }) = ByteArrayOutputStream().also { out ->
        AdRulesBuilder(known).run {
            text.lineSequence().forEach(::add)
            write(out)
        }
    }.toByteArray()

    private fun rules(text: String, known: (String) -> Boolean = { false }) = AdRules.read(ByteBuffer.wrap(file(text, known)))!!

    private fun AdRules.Hiding.all() = groups.flatMap { it.split(AdRules.SEPARATOR) } + rules

    /** All that is hidden on a page that has every one of [names]. */
    private fun AdRules.hidden(host: String, vararg names: String) = site(host).run { begin().all() + named(names.toList()).all() }

    private val pages = listOf(
        null, "news.example", "www.site.co.id", "sub.site.co.id", "blog.example", "a.blog.example", "www.trusted.example",
        "other.example", "plain.example", "own-style.example", "www.own.example", "Cdn.Tracker.example", "example",
    )

    private fun same(url: String) {
        for (page in pages) {
            assertEquals("$url on $page", filters.blocks(url, page), rules.blocks(url, page))
            assertEquals("$url excepted on $page", filters.excepted(url, page), rules.excepted(url, page))
        }
    }

    @Test fun sameAnswers() {
        assertEquals(filters.size, rules.size)
        assertEquals(1, rules("||a.example^\n! ||b.example^").size)
        listOf(
            "https://ad.doubleclick.net/x.js", "https://notdoubleclick.net/", "https://ad.doubleclick.net/allowed/x",
            "https://doubleclick.net", "https://doubleclick.net/allowedx", "https://cdn.tracker.example/t.js", "http://own.example/a",
            "https://news.example/ads/1.png", "https://news.example/article", "https://news.example/a/b/pixel?id=3", "https://news.example/pixel?",
            "https://shop.example", "https://shop.example/", "https://port.example:8443/x/y", "https://port.example/x",
            "https://user:pw@port.example:8443/x", "https://cdn.example/lib/a.js", "https://cdn.example/library",
            "https://c.example/img/banner-ad.png", "https://c.example/img/mybanner-ad.png", "https://c.example/ads/a/b/top?x",
            "https://c.example/ads/a/b/topper", "https://c.example/ads/x/top", "https://promo.example/", "http://promo.example/",
            "https://x.example/?u=https://promo.a", "https://x.example/a-sponsor-/b", "https://x.example/a-sponsor-b", "https://x.example/a-sponsor-",
            "https://x.example/film.swf", "https://x.example/film.swf?x", "https://x.example/?a=1&ADUNIT=4", "https://onlyon.example/x",
            "https://[2001:db8::1]:80/ads/x/top", "https://host.example?ads", "about:blank", "data:image/png;base64,AAAA", "", "https://", "//x",
        ).forEach(::same)
    }

    /** Addresses put together at random from the pieces of the rules: also those that nearly match. */
    @Test fun sameAnswersAtRandom() {
        val random = Random(7)
        val hosts = Regex("""[a-z-]+(?:\.[a-z-]+)*\.(?:net|example|co\.id)""").findAll(lists).map { it.value }.distinct().toList()
        val pieces = listOf("ads", "/", "/", "top", "banner-ad.", "-sponsor-", "pixel?", "&adunit=", ".swf", "x", "allowed", "lib", "_", ".", "?", "%2f", "|", "*", "^", ":", "8443")
        repeat(20_000) {
            val host = (if (random.nextBoolean()) "cdn." else "") + hosts[random.nextInt(hosts.size)]
            val port = if (random.nextInt(6) == 0) ":8443" else ""
            val rest = (0 until random.nextInt(7)).joinToString("") { pieces[random.nextInt(pieces.size)] }
            same("http" + (if (random.nextBoolean()) "s" else "") + "://" + host + port + (if (rest.isEmpty() || rest[0] in "/?") "" else "/") + rest)
        }
    }

    @Test fun sameHiding() {
        for (page in pages.filterNotNull()) {
            val names = filters.hiding(page).mapNotNull(AdRulesBuilder::nameOf).distinct()
            assertEquals(page, filters.hiding(page).sorted(), rules.hidden(page, *names.toTypedArray()).sorted())
        }
    }

    @Test fun onlyForTheNamesOnThePage() {
        val r = rules((1..250).joinToString("\n") { "##.ad$it\n##[data-ad='$it']" } + "\n###ad7\n##.ad7 > a\nsite.example#@#.ad7")
        val page = r.site("a.example")
        assertEquals(3, page.begin().groups.size)
        assertEquals(250, page.begin().all().size)
        assertEquals(emptyList<String>(), page.begin(own = true).all())
        assertEquals(listOf(".ad7", ".ad7 > a", "#ad7"), page.named(listOf(".ad7", "#ad7", ".ad", "#ad9")).all())
        assertEquals(listOf(".ad7 > a"), r.site("site.example").named(listOf(".ad7")).all())
        assertEquals(true, page.named(listOf(".x")).isEmpty)
    }

    @Test fun namesOfSelectors() {
        for ((selector, name) in listOf(
            ".ad" to ".ad", "#ad-1_x" to "#ad-1_x", "div.ad.big" to ".ad", "html > body > #top .ad" to "#top", ":not(.x) > .y" to ".y",
            "[data-x=\".no\"] .yes" to ".yes", ".a:has(> .b)" to ".a", "amp-ad" to null, ".a, .b" to null, ".w-\\[5px\\]" to null, "#\\31 23" to null,
            "[class^=\"ad\"]" to null, "a[href^=\"https://Ads.example/\"]" to "^hads.", "[href^=\"http://1001win.fun\"]" to "^h1001", "[href^=\"https://a\"]" to null,
            "[href^=\"/go\"]" to null, "[href*=\"https://ads.example\"]" to null, "img[alt^=\"1188POKER\" i]" to "^a1188", "[title=\"ALTogel\" i]" to "^talto",
            "a[href^=\"https://ads.example\"] > img.x" to ".x", ".ü" to ".ü", "[title^=\"unclosed" to null,
        )) assertEquals(selector, name, AdRulesBuilder.nameOf(selector))
    }

    /** Hosts written in part, which [AdFilters] does not take. */
    @Test fun partOfAHost() {
        val r = rules("||116poker.${'$'}third-party\n||ads*.example.com^\n||adservice.google.\n||img.*/banner/")
        assertEquals(true, r.blocks("https://116poker.net/x", "manga.example"))
        assertEquals(true, r.blocks("https://www.116poker.com/x", "manga.example"))
        assertEquals(false, r.blocks("https://www.116poker.com/x", "116poker.com"))
        assertEquals(false, r.blocks("https://a116poker.com/x", "manga.example"))
        assertEquals(false, r.blocks("https://x.example/116poker.com", "manga.example"))
        assertEquals(true, r.blocks("https://ads7.example.com/", null))
        assertEquals(true, r.blocks("https://a.ads.example.com", null))
        assertEquals(false, r.blocks("https://bads.example.com/", null))
        assertEquals(true, r.blocks("https://adservice.google.co.id/x", null))
        assertEquals(true, r.blocks("https://user@img.example:80/banner/1.png", null))
        assertEquals(false, r.blocks("https://x.example/?u=//img.example/banner/", null))
    }

    @Test fun windows() {
        val r = rules("""
            ||pop.example^${'$'}popup
            ||bandarq.${'$'}popup,third-party
            ||both.example^${'$'}popup,script
            ||whole.example^${'$'}document
            ||request.example^
            /pop-under?${'$'}popup,domain=manga.example
            @@||pop.example/ok^${'$'}popup
        """.trimIndent())
        assertEquals(false, r.blocks("https://pop.example/x", "manga.example"))
        assertEquals(true, r.blocksWindow("https://pop.example/x", "manga.example"))
        assertEquals(false, r.blocksWindow("https://pop.example/ok", "manga.example"))
        assertEquals(true, r.exceptedWindow("https://pop.example/ok", "manga.example"))
        assertEquals(true, r.blocksWindow("https://www.bandarq.net/", "manga.example"))
        assertEquals(true, r.blocks("https://both.example/x", "manga.example"))
        assertEquals(true, r.blocksWindow("https://both.example/x", "manga.example"))
        assertEquals(true, r.blocksWindow("https://whole.example/", null))
        assertEquals(false, r.blocks("https://whole.example/x.js", null))
        assertEquals(false, r.blocksWindow("https://request.example/", "manga.example"))
        assertEquals(true, r.blocksWindow("https://x.example/pop-under?id=1", "www.manga.example"))
        assertEquals(false, r.blocksWindow("https://x.example/pop-under?id=1", "other.example"))
    }

    /** "manga.*": the site under any ending, as lists name those that move often. */
    @Test fun anyEnding() {
        val r = rules("manga.*##.box\nmanga.*#@#.ad\n##.ad\n||cdn.example^${'$'}domain=manga.*\n@@||calm.*^${'$'}generichide")
        for (host in listOf("manga.com", "www.manga.co.id", "manga.tv")) {
            assertEquals(host, listOf(".box"), r.hidden(host, ".ad", ".box"))
            assertEquals(host, true, r.blocks("https://cdn.example/x", host))
        }
        for (host in listOf("mymanga.com", "manga.blog.com", "manga")) {
            assertEquals(host, listOf(".ad"), r.hidden(host, ".ad", ".box"))
            assertEquals(host, false, r.blocks("https://cdn.example/x", host))
        }
        assertEquals(false, r.site("www.calm.org").common)
        assertEquals(true, r.site("calm.other.org").common)
    }

    @Test fun whatARequestIsFor() {
        val r = rules("||a.example^${'$'}image\n||b.example^${'$'}~script\n||c.example^${'$'}ping\n||d.example^${'$'}ping,image\n||e.example^")
        val image = AdRules.kindsOf("image/avif,image/webp,*/*;q=0.8")
        val any = AdRules.kindsOf("*/*")
        assertEquals(listOf(true, true, false, true, true), "abcde".map { r.blocks("https://$it.example/x", null, image) })
        assertEquals(listOf(false, true, false, false, true), "abcde".map { r.blocks("https://$it.example/x", null, any) })
        assertEquals(listOf(true, true, false, true, true), "abcde".map { r.blocks("https://$it.example/x", null) })
        assertEquals(listOf(false, false, false, false, true), "abcde".map { r.blocks("https://$it.example/x", null, AdRules.SCRIPT) })
    }

    @Test fun partsAndRulesTakenBack() {
        val r = rules("""
            ||one.example^${'$'}third-party,script
            ||two.example^
            ||one.example^${'$'}script,third-party,badfilter
            !#if env_firefox
            ||three.example^
            !#else
            ||four.example^
            !#if !env_mobile
            ||five.example^
            !#endif
            !#endif
            ||six.example^
            # ||seven.example^
            #?#.box:-abp-has(> .sponsor)
            #?#.box:-abp-contains(Iklan)
        """.trimIndent())
        assertEquals(
            listOf(false, true, false, true, false, true, false),
            listOf("one", "two", "three", "four", "five", "six", "seven").map { r.blocks("https://$it.example/x", "page.example") },
        )
        assertEquals(listOf(".box:has(> .sponsor)"), r.hidden("a.example", ".box"))
    }

    /** Whole hosts that the domain list has are left out; what else the rules say about them stays. */
    @Test fun knownHosts() {
        val r = rules("||ads.example^\n||ads.example^${'$'}third-party\n||ads.example^${'$'}~third-party\n||ads.example/x\n||other.example^\n@@||ads.example^${'$'}domain=a.example") { it == "ads.example" }
        assertEquals(false, r.blocks("https://ads.example/y", "page.example"))
        assertEquals(true, r.blocks("https://ads.example/x", "page.example"))
        assertEquals(true, r.blocks("https://ads.example/y", "www.ads.example"))
        assertEquals(true, r.excepted("https://ads.example/y", "a.example"))
        assertEquals(true, r.blocks("https://other.example/y", "page.example"))
    }

    @Test fun somethingElse() {
        assertNull(AdRules.read(ByteBuffer.wrap(ByteArray(0))))
        assertNull(AdRules.read(ByteBuffer.wrap(ByteArray(200))))
        assertNull(AdRules.read(ByteBuffer.wrap(file(lists).copyOf(120))))
        assertNotNull(AdRules.read(ByteBuffer.wrap(file(""))))
    }

    @Test fun importantOverridesExceptionsAndKeepsV1Header() {
        val raw = file(
            """
            ||force.example^${'$'}important
            @@||force.example^
            @@||docskip.example^${'$'}document
            ||popforce.example^${'$'}popup,important
            @@||popforce.example^${'$'}popup
            ||cancelled.example^${'$'}important
            ||cancelled.example^${'$'}important,badfilter
            ||normal.example^
            """.trimIndent(),
            known = { it == "force.example" },
        )
        // Header stays VERSION = 1 so older apps read the 10 v1 sections cleanly.
        val buf = ByteBuffer.wrap(raw)
        assertEquals(AdRules.MAGIC, buf.getInt(0))
        assertEquals(AdRules.VERSION, buf.getInt(4))
        assertEquals(AdRules.TRAILER_MAGIC, buf.getInt(raw.size - 4))
        val r = AdRules.read(buf)!!
        // $important overrides @@ network exception, even when host is already in DomainSet.
        assertEquals(true, r.blocks("https://force.example/ad.js", "news.example"))
        assertEquals(false, r.excepted("https://force.example/ad.js", "news.example"))
        // @@$document still exempts the whole page.
        assertEquals(false, r.blocks("https://force.example/ad.js", "docskip.example"))
        assertEquals(true, r.excepted("https://force.example/ad.js", "docskip.example"))
        // $popup,important overrides @@$popup.
        assertEquals(true, r.blocksWindow("https://popforce.example/p", "news.example"))
        assertEquals(false, r.exceptedWindow("https://popforce.example/p", "news.example"))
        // badfilter still cancels $important rules.
        assertEquals(false, r.blocks("https://cancelled.example/ad.js", "news.example"))
        // Normal v1 file without trailer still parses cleanly.
        val plainV1 = file("||normal.example^")
        assertEquals(false, ByteBuffer.wrap(plainV1).getInt(plainV1.size - 4) == AdRules.TRAILER_MAGIC)
        assertEquals(true, AdRules.read(ByteBuffer.wrap(plainV1))!!.blocks("https://normal.example/x", "news.example"))
    }
}
