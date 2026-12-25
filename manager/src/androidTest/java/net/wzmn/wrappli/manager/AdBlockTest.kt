package net.wzmn.wrappli.manager

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import net.wzmn.wrappli.webmanifest.AdRules
import net.wzmn.wrappli.webmanifest.DomainSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Ad blocking goes on by itself: the real lists are downloaded and worked through on the device. */
@RunWith(AndroidJUnit4::class)
class AdBlockTest {
    private fun map(f: java.io.File) = RandomAccessFile(f, "r").channel.use { it.map(FileChannel.MapMode.READ_ONLY, 0, it.size()) }

    @Test fun goesOnByItself() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val t = SystemClock.uptimeMillis()
        AdBlock.begin(ctx)
        assertTrue(AdBlock.isOn(ctx))
        while ((AdBlock.version(ctx) == 0L || AdBlock.state.value.busy != null) && AdBlock.state.value.error == null && SystemClock.uptimeMillis() - t < 300_000) SystemClock.sleep(500)
        val s = AdBlock.state.value
        Log.i("WrappliTest", "ad blocking: ${s.domains} domains, ${s.rules} rules after ${SystemClock.uptimeMillis() - t} ms, ${s.error}; files ${AdBlock.domainsFile(ctx).length()} ${AdBlock.rulesFile(ctx).length()} ${AdBlock.filtersFile(ctx).length()}")
        // A list's server may be away; that is no fault of the app.
        assumeTrue(s.error ?: "", AdBlock.version(ctx) != 0L)
        val domains = DomainSet.read(map(AdBlock.domainsFile(ctx)))!!
        val rules = AdRules.read(map(AdBlock.rulesFile(ctx)))!!
        assertTrue("${s.domains} ${domains.size}", domains.size > 100_000)
        if (s.error == null) assertTrue("${rules.size}", rules.size > 100_000)
        val ads = listOf("securepubads.g.doubleclick.net", "pagead2.googlesyndication.com", "www.google-analytics.com")
        for (host in ads) assertTrue(host, domains.contains(host) || rules.blocks("https://$host/x.js", "www.detik.com"))
        assertEquals(false, rules.blocks("https://cdn.detik.net.id/assets/app.js", "www.detik.com", AdRules.kindsOf("*/*")))
        val page = rules.site("www.detik.com")
        assertTrue(page.common)
        assertTrue(!page.named(listOf(".ads-box", "#ad-container")).isEmpty)
        val t2 = SystemClock.elapsedRealtimeNanos()
        repeat(2000) { rules.blocks("https://cdn.example.com/a/b/c$it.js?x=1&adunit=2", "www.detik.com") }
        Log.i("WrappliTest", "one address: ${(SystemClock.elapsedRealtimeNanos() - t2) / 2_000_000} us, a page's beginning: ${page.begin().groups.sumOf { it.length }} characters")
    }
}
