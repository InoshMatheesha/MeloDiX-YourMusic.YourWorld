package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** Values and knob places of the glass slider. */
class SlideMathTest {
    private val density = Density(2f)

    @Test
    fun aSnappingSliderOnlyGivesItsStops() {
        val seconds = 0f..12f
        assertEquals(8f, SlideMath.value(0.65f, seconds, stops = 12, snap = true), 0.0001f)
        assertEquals(0f, SlideMath.value(0.03f, seconds, stops = 12, snap = true), 0f)
        assertEquals(12f, SlideMath.value(1.4f, seconds, stops = 12, snap = true), 0f)
    }

    @Test
    fun aFreeSliderGivesEverythingBetween() {
        val strength = 0.1f..1f
        assertEquals(0.55f, SlideMath.value(0.5f, strength, stops = 9, snap = false), 0.0001f)
        assertEquals(0.5f, SlideMath.fraction(0.55f, strength), 0.0001f)
        assertEquals(0f, SlideMath.fraction(0f, strength), 0f)
    }

    @Test
    fun theKnobIsWhereTheFingerPutsIt() {
        val ends = SlideEnds(margin = 10.dp, share = 0.1f)
        // 10 dp at density 2 and a tenth of 400: from 60 to 340.
        assertEquals(60f, ends.x(0f, 400f, density), 0.001f)
        assertEquals(340f, ends.x(1f, 400f, density), 0.001f)
        for (f in listOf(0f, 0.25f, 0.8f, 1f)) {
            assertEquals(f, ends.fraction(ends.x(f, 400f, density), 400f, density), 0.0001f)
        }
        assertEquals(0f, ends.fraction(-50f, 400f, density), 0f)
        assertEquals(1f, ends.fraction(900f, 400f, density), 0f)
    }
}
