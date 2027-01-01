package net.wzmn.wrappli.webmanifest

import org.junit.Assert.assertEquals
import org.junit.Test

class LineMeterTest {
    /** What the meter says after receiving [kb] each half second. */
    private fun after(vararg kb: Int, wasSlow: Boolean = false): Boolean? = LineMeter(wasSlow).run {
        var sum = 7_000_000L
        add(100, sum)
        kb.forEachIndexed { i, k -> sum += k * 1000L; add(100 + (i + 1) * LineMeter.EVERY_MS, sum) }
        slow
    }

    @Test fun `a slow line gives little and always as much`() = assertEquals(true, after(3, 20, 60, 63, 58, 61))
    @Test fun `also a very slow one`() = assertEquals(true, after(9, 8, 9, 8))
    @Test fun `an Android that tells once a second`() = assertEquals(true, after(0, 120, 0, 125, 0, 118, 0, 122))
    @Test fun `a slow line that goes up and down`() = assertEquals(true, after(62, 30, 71, 25, 58, 66, 28, 60))
    @Test fun `up and down with pauses is the site`() = assertEquals(null, after(62, 5, 71, 25, 3, 66, 28, 60))
    @Test fun `too short to tell`() = assertEquals(null, after(60, 63, 58))
    @Test fun `a slow site says nothing about the line`() = assertEquals(null, after(5, 70, 0, 12, 90, 3, 40, 0, 0))
    @Test fun `next to nothing says nothing either`() = assertEquals(null, after(1, 1, 1, 1, 1))
    @Test fun `a fast second is enough`() = assertEquals(false, after(10, 170, 20, 20, 20, 20))
    @Test fun `a line that got fast after all`() = assertEquals(false, after(60, 60, 60, 60, 400))
    @Test fun `one quick moment does not end a slow line`() = assertEquals(true, after(60, 170, 62, 61, 60, 63, wasSlow = true))
    @Test fun `two do`() = assertEquals(false, after(60, 170, 62, 165, wasSlow = true))
    @Test fun `so does a very quick one`() = assertEquals(false, after(60, 60, 400, wasSlow = true))
    @Test fun `neither slow nor fast`() = assertEquals(null, after(120, 125, 118, 122, 120))
}
