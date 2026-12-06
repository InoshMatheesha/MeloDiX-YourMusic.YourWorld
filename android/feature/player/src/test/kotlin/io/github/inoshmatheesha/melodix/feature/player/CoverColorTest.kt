package io.github.inoshmatheesha.melodix.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverColorTest {

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun greyBlackAndWhiteCoversGiveNoColour() {
        val pixels = IntArray(30) { i -> listOf(rgb(0, 0, 0), rgb(255, 255, 255), rgb(128, 128, 128))[i % 3] }
        assertNull(CoverColor.vividColorOf(pixels))
    }

    @Test
    fun theMainVividColourWinsOverASmallAccent() {
        // Mostly red, a little blue, lots of black (like a dark cover with a red jacket).
        val pixels = IntArray(100) { 0 }.also { array ->
            for (i in array.indices) {
                array[i] = when {
                    i < 40 -> rgb(200, 20, 20)
                    i < 45 -> rgb(20, 20, 220)
                    else -> rgb(5, 5, 5)
                }
            }
        }
        assertEquals(rgb(200, 20, 20), CoverColor.vividColorOf(pixels))
    }

    @Test
    fun seeThroughPixelsAreIgnored() {
        val clearGreen = (0x10 shl 24) or (20 shl 16) or (220 shl 8) or 20
        val pixels = IntArray(50) { if (it < 40) clearGreen else rgb(240, 160, 30) }
        assertEquals(rgb(240, 160, 30), CoverColor.vividColorOf(pixels))
    }

    @Test
    fun thePaletteHasASecondColourFromAnotherHue() {
        // Purple and pink, like the cover in the design, and a little red next to the pink.
        val purple = rgb(130, 40, 220)
        val pink = rgb(230, 60, 160)
        val pixels = IntArray(100) { i ->
            when {
                i < 50 -> purple
                i < 80 -> pink
                else -> rgb(5, 5, 5)
            }
        }
        val palette = CoverColor.paletteOf(pixels)!!
        assertEquals(purple, palette[0])
        assertEquals(pink, palette[1])
    }

    @Test
    fun aOneColourCoverUsesItTwice() {
        val red = rgb(200, 20, 20)
        val palette = CoverColor.paletteOf(IntArray(10) { red })!!
        assertEquals(red, palette[0])
        assertEquals(red, palette[1])
    }

    @Test
    fun clockAndLeftTimeFormats() {
        assertEquals("0:00", formatClock(-5))
        assertEquals("3:21", formatClock(201_000))
        assertEquals("1:02:03", formatClock(3_723_000))
        assertEquals(2L to 29L, minutesAndHours((2 * 60 + 29) * 60_000L))
        assertEquals(0L to 45L, minutesAndHours(45 * 60_000L + 10_000))
    }
}
