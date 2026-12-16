package net.wzmn.wrappli.apkengine

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Not a test: writes a demo app to look at on a phone, when WRAPPLI_DEMO_OUT is set.
 * Package `net.wzmn.wrappli.demo`, so it never clashes with real apps. Signed with a fresh key.
 * With WRAPPLI_DEMO_OUT2 and WRAPPLI_DEMO_CONFIG2 also a second one, `net.wzmn.wrappli.demo2`, with the same key.
 */
class DemoApk {
    @Test fun writeDemo() {
        val out = System.getenv("WRAPPLI_DEMO_OUT")
        assumeTrue(out != null)
        val config = System.getenv("WRAPPLI_DEMO_CONFIG")
            ?: """{"name":"Demo","startUrl":"https://example.org/","scope":"https://example.org/","menuStyle":"header"}"""
        val template = File(System.getProperty("wrappli.templateApk"))
        val key = SigningKey.generate()
        System.getenv("WRAPPLI_DEMO_OUT2")?.let { out2 ->
            val config2 = System.getenv("WRAPPLI_DEMO_CONFIG2").toByteArray()
            ApkEngine.build(template, ShellSpec("net.wzmn.wrappli.demo2", "Demo 2", 1, config2, "example.com"), key, File(out2))
        }
        ApkEngine.build(template, ShellSpec("net.wzmn.wrappli.demo", "Demo", 1, config.toByteArray(), "example.org", cleartext = "\"plainHttp\"" in config), key, File(out))
    }
}
