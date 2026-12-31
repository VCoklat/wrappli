package net.wzmn.wrappli.webmanifest

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Not a test of its own: makes the ad lists that come along in Wrappli's own package, so that ads are refused from the first
 * start on, without a download (scripts/seed-lists.sh). WRAPPLI_SEED: a folder with the lists, `hosts` and `rules-1`…, and
 * where the result goes.
 */
class SeedLists {
    @Test fun make() {
        val dir = System.getenv("WRAPPLI_SEED")?.let(::File)
        assumeTrue(dir != null)
        val hosts = DomainSet.Builder()
        File(dir, "hosts").useLines { l -> l.forEach { hosts.addLine(it, "wildcard") } }
        val domains = File(dir, "domains.bin")
        val unique = domains.outputStream().use { hosts.write(it) }
        val known = DomainSet.read(ByteBuffer.wrap(domains.readBytes()))!!
        val rules = AdRulesBuilder { known.contains(it) }
        dir!!.listFiles { f -> f.name.startsWith("rules-") }!!.sortedBy { it.name }.forEach { f ->
            f.useLines { l -> l.forEach(rules::add) }
            rules.endOfList()
        }
        val out = File(dir, "rules.bin")
        out.outputStream().use { rules.write(it) }
        assertTrue("domains $unique, rules ${rules.size}", unique > 50_000 && rules.size > 50_000 && AdRules.read(ByteBuffer.wrap(out.readBytes())) != null)
        // when it was made, and what is in it
        File(dir, "seed.txt").writeText("${System.currentTimeMillis()} $unique ${rules.size}\n")
        println("seed: $unique domains, ${rules.size} rules, ${domains.length() + out.length()} bytes")
    }
}
