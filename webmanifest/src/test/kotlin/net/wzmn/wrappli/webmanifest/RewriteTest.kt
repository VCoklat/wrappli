package net.wzmn.wrappli.webmanifest

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/** The faster forms give what the plain ones before them gave. */
class RewriteTest {
    private val second = setOf("co", "com", "org", "net", "gov", "ac", "edu", "muni", "idf", "k12", "ltd", "plc", "or", "ne", "go", "gob", "nic", "mil")

    private fun bySplitting(host: String): String {
        val labels = host.lowercase().trimEnd('.').split('.')
        if (labels.size <= 2) return labels.joinToString(".")
        val three = labels.last().length == 2 && labels[labels.size - 2] in second
        return labels.takeLast(if (three) 3 else 2).joinToString(".")
    }

    private val byRegex = Regex("^[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?(\\.[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?)+$")

    private fun names(): Sequence<String> {
        val pieces = listOf("a", "b7", "co", "il", "uk", "com", "_x", "-", ".", ".", ".", "A", " ", "é", "\n")
        val random = Random(1)
        return generateSequence { (0 until random.nextInt(0, 9)).joinToString("") { pieces[random.nextInt(pieces.size)] } }.take(100_000)
    }

    @Test
    fun registrableAsBefore() {
        for (s in names()) assertEquals(s, bySplitting(s), AdFilters.registrable(s))
    }

    @Test
    fun hostNamesAsBefore() {
        for (s in names()) assertEquals(s, byRegex.matches(s), DomainSet.isHost(s))
    }
}
