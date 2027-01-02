package net.wzmn.wrappli.manager

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.net.InetAddress
import javax.net.ssl.SSLPeerUnverifiedException
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The line to the push server is only used with that server's own certificate. */
@RunWith(AndroidJUnit4::class)
class PushLineTest {
    private fun reach(host: String) = assumeTrue("no way to $host", runCatching { InetAddress.getByName(host) }.isSuccess)

    @Test fun mozillaIsReached() {
        reach("push.services.mozilla.com")
        try {
            TinyWebSocket.connect("wss://push.services.mozilla.com/", "push-notification").close()
        } catch (e: SSLPeerUnverifiedException) {
            throw AssertionError("its own certificate is refused", e)
        } catch (e: IOException) {
            assumeTrue("the server is away: $e", false)
        }
    }

    @Test fun anotherSitesCertificateIsRefused() {
        // the same server under a name that its certificate is not for
        val address = runCatching { InetAddress.getByName("push.services.mozilla.com").hostAddress }.getOrNull()
        assumeTrue("no way to it", address != null && ':' !in address)
        val e = runCatching { TinyWebSocket.connect("wss://$address/", "push-notification").close() }.exceptionOrNull()
        assertTrue("$e", e is javax.net.ssl.SSLException)
    }
}
