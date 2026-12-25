package net.wzmn.wrappli.shell

import android.net.Uri
import android.os.SystemClock
import android.webkit.WebResourceRequest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.Socket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Against scripts/slow-server.py on the computer that runs the emulator: what Android counts tells a slow line. */
@RunWith(AndroidJUnit4::class)
class SlowLineTest {
    private val run = InstrumentationRegistry.getInstrumentation()
    private val app = run.targetContext

    /** Receives for [ms] what the server gives when asked for so many kilobytes a second. */
    private fun receive(kbPerSecond: Int, ms: Long): Boolean = runCatching {
        Socket("10.0.2.2", 8099).use { s ->
            s.getOutputStream().write("$kbPerSecond\n".toByteArray())
            val input = s.getInputStream()
            val bytes = ByteArray(8192)
            val end = SystemClock.uptimeMillis() + ms
            while (SystemClock.uptimeMillis() < end && input.read(bytes) > 0) Unit
        }
    }.isSuccess

    private fun font(name: String) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse("https://cdn.example/$name")
        override fun isForMainFrame() = false
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }.let { Performance.intercept(it, "news.example") }

    @After fun forget() {
        run.runOnMainSync { SlowLine.stop() }
        app.getSharedPreferences("wrappli", 0).edit().remove("slowLine").commit()
        SlowLine.recall(app)
    }

    @Test fun aSlowLineIsRecognisedAndRemembered() {
        assumeTrue("no server", receive(1000, 100))
        var changes = 0
        run.runOnMainSync { SlowLine.measure(app) { changes++ } }
        assertTrue(receive(120, 5_000))
        assertTrue(SlowLine.slow)
        assertEquals(1, changes)
        assertNotNull(font("text.woff2"))
        assertNull(font("fa-solid-icons.woff2"))
        // at the next start
        SlowLine.recall(app)
        assertTrue(SlowLine.slow)
        run.runOnMainSync { SlowLine.measure(app) { changes++ } }
        assertTrue(receive(2000, 2_500))
        assertFalse(SlowLine.slow)
        assertEquals(2, changes)
        assertNull(font("text.woff2"))
        SlowLine.recall(app)
        assertFalse(SlowLine.slow)
    }
}
