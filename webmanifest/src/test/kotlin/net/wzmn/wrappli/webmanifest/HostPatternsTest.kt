package net.wzmn.wrappli.webmanifest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostPatternsTest {
    @Test fun normalizes() {
        assertEquals("cal.example.com", HostPatterns.normalize(" https://Cal.Example.com/x?y "))
        assertEquals("*.int.example.net", HostPatterns.normalize("*.int.example.net"))
        assertEquals("example.com", HostPatterns.normalize("example.com:443"))
        assertNull(HostPatterns.normalize("*.com"))
        assertNull(HostPatterns.normalize("localhost"))
        assertNull(HostPatterns.normalize("192.168.1.2"))
        assertNull(HostPatterns.normalize("a..b"))
        assertNull(HostPatterns.normalize("foo.*.com"))
    }

    @Test fun matches() {
        assertTrue(HostPatterns.matches("*.int.example.net", "cal.int.example.net"))
        assertTrue(HostPatterns.matches("*.int.example.net", "a.b.int.example.net"))
        assertTrue(HostPatterns.matches("*.int.example.net", "int.example.net"))
        assertFalse(HostPatterns.matches("*.int.example.net", "badint.example.net"))
        assertFalse(HostPatterns.matches("cal.example.com", "x.cal.example.com"))
    }

    @Test fun readsScopeExtensions() {
        val m = Json.parseObject("""{"scope_extensions":[{"type":"origin","origin":"https://*.int.example.net"},"https://other.example.org",
            {"type":"origin","origin":"http://plain.example.org"},{"type":"origin","origin":"https://x.example.org/path"},{"type":"origin","origin":"https://p.example.org:8443"}]}""")
        assertEquals(listOf("*.int.example.net", "other.example.org"), HostPatterns.fromManifest(m["scope_extensions"]))
    }

    @Test fun manifestCarriesThem() {
        val w = WebManifestParser.parse("""{"start_url":"/","scope_extensions":[{"type":"origin","origin":"https://*.int.example.net"}]}""",
            "https://home.int.example.net/manifest.json", "https://home.int.example.net/")
        assertEquals(listOf("*.int.example.net"), w.scopeExtensions)
        val meta = SiteMetadata("Home", "https://home.int.example.net/", "https://home.int.example.net/", "standalone", null, null, emptyList(), true, scopeHosts = w.scopeExtensions)
        assertEquals(w.scopeExtensions, SiteMetadata.fromJson(Json.parseObject(Json.write(meta.toJson()))).scopeHosts)
    }

    @Test fun association() {
        val file = """{"https://home.int.example.net/":{"scope":"/"}}"""
        assertTrue(HostPatterns.associationNames(file, "https://home.int.example.net/start"))
        assertTrue(HostPatterns.associationNames("""{"https://home.int.example.net":{}}""", "https://home.int.example.net/"))
        assertFalse(HostPatterns.associationNames(file, "https://evil.example.com/"))
        assertFalse(HostPatterns.associationNames("not json", "https://home.int.example.net/"))
    }
}
