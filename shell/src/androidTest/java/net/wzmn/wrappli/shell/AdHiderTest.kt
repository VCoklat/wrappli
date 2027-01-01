package net.wzmn.wrappli.shell

import android.os.SystemClock
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import net.wzmn.wrappli.webmanifest.AdRules
import net.wzmn.wrappli.webmanifest.AdRulesBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Ad boxes are hidden in a real WebView: those in the page's HTML, and those that a script adds later. */
@RunWith(AndroidJUnit4::class)
class AdHiderTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private lateinit var web: WebView

    private fun rules(lists: String) = ByteArrayOutputStream().also { out ->
        AdRulesBuilder().run {
            lists.trimIndent().lineSequence().forEach(::add)
            write(out)
        }
    }.let { AdRules.read(ByteBuffer.wrap(it.toByteArray()))!! }

    private fun js(code: String): String {
        val done = CountDownLatch(1)
        var answer = ""
        run.runOnMainSync { web.evaluateJavascript(code) { answer = it; done.countDown() } }
        done.await(10, TimeUnit.SECONDS)
        return answer
    }

    private fun await(expected: String, code: String) {
        val end = SystemClock.uptimeMillis() + 20_000
        var now = js(code)
        while (now != expected && SystemClock.uptimeMillis() < end) {
            SystemClock.sleep(200)
            now = js(code)
        }
        assertEquals(expected, now)
    }

    @Test fun hidesAdsAndNothingElse() {
        val rules = rules(
            """
            ##.ad-box
            ###side-ad
            ##[data-ad-slot]
            ##a[href^="https://promo.example/"]
            ##.gone
            www.news.example##.local-ad
            www.news.example#@#.gone
            other.example##.text
            """,
        )
        val page = """
            <!doctype html><title>t</title><p id=a class="big ad-box">x</p><p id=side-ad>x</p><p id=c data-ad-slot=1>x</p>
            <a id=d href="https://promo.example/1">x</a><p id=e class=gone>x</p><p id=f class=local-ad>x</p><p id=g class=text>x</p>
        """.trimIndent()
        val told = ArrayList<String>()
        run.runOnMainSync {
            web = WebView(run.targetContext)
            web.settings.javaScriptEnabled = true
            AdHider.install(web) { host, names, reply ->
                told += names
                AdHider.answer(rules, host!!, names)?.let(reply::postMessage)
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                    WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(page.toByteArray()))
            }
            web.loadUrl("https://www.news.example/")
        }
        val shown = "Array.from(document.querySelectorAll('[id]')).filter(function(e){return getComputedStyle(e).display!=='none'}).map(function(e){return e.id}).join()"
        await("\"e,g\"", shown)
        assertEquals("the page cannot see the way to the app", "\"undefined\"", js("typeof wrappliAds"))
        js("document.body.insertAdjacentHTML('beforeend','<div><p id=h class=ad-box>x</p><p id=i class=text>x</p></div>')")
        await("\"e,g,i\"", shown)
        // Each name is told once: after the page's own only the two new ids.
        SystemClock.sleep(600)
        run.runOnMainSync {
            // (a page that comes in pieces tells them in pieces)
            assertEquals(told.toString(), listOf(".big", ".ad-box", "#a", "#side-ad", "#c", "#d", "^hprom", ".gone", "#e", ".local-ad", "#f", ".text", "#g", "#h", "#i"), told.flatMap { it.split('\u0001') }.filter { it.isNotEmpty() })
            // (on a slow machine the page's own last piece comes along with them)
            assertTrue(told.toString(), told.last().endsWith("#h\u0001#i"))
            web.destroy()
        }
    }
}
