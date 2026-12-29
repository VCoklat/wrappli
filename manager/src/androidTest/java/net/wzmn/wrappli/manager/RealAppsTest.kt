package net.wzmn.wrappli.manager

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import net.wzmn.wrappli.apkengine.PackageNames
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Makes apps as Wrappli itself does, with the settings a new app starts with and the real ad lists, for
 * scripts/smoke-sites.sh to install and use. Only when asked to: `-e sites https://a/,https://b/`.
 */
@RunWith(AndroidJUnit4::class)
class RealAppsTest {
    @Test fun makes() {
        val sites = InstrumentationRegistry.getArguments().getString("sites")
        assumeTrue(sites != null)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        AdBlock.begin(ctx)
        val t = SystemClock.uptimeMillis()
        while ((AdBlock.version(ctx) == 0L || AdBlock.state.value.busy != null) && AdBlock.state.value.error == null && SystemClock.uptimeMillis() - t < 240_000) SystemClock.sleep(500)
        Log.i("WrappliTest", "lists: version ${AdBlock.version(ctx)}, ${AdBlock.state.value.domains} domains, ${AdBlock.state.value.error}")
        val out = File(ctx.getExternalFilesDir(null), "made").apply { deleteRecursively(); mkdirs() }
        for (address in sites!!.split(',')) {
            val uri = Uri.parse(address)
            val now = System.currentTimeMillis()
            val record = AppDefaults.current(ctx).record.copy(
                packageName = PackageNames.forHost(uri.host!!), label = uri.host!!, startUrl = address, scope = "https://${uri.host}/",
                versionCode = 1, createdAt = now, updatedAt = now,
            )
            AppStore.save(ctx, record)
            val apk = AppFactory.build(ctx, record, null)
            apk.copyTo(File(out, "${record.packageName}.apk"), overwrite = true)
            assertTrue(apk.length() > 0)
        }
    }
}
