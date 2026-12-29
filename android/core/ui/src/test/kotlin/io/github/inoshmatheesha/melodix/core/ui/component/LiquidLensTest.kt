package io.github.inoshmatheesha.melodix.core.ui.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tab bar's lens: inside the bar at rest, bigger than it when lifted, a circle when folded. */
class LiquidLensTest {

    private fun frame(position: Float = 0f, lift: Float = 0f, speed: Float = 0f, fold: Float = 0f) =
        LiquidLens.frame(position, lift, speed, tab = 74f, inset = 4f, barHeight = 68f, fold = fold)

    @Test
    fun atRestItCoversItsTabInsideTheBar() {
        val f = frame(position = 2f)
        assertEquals(4f + 2.5f * 74f, f.centerX, 1e-3f)
        assertEquals(74f, f.size.width, 1e-3f)
        assertEquals(60f, f.size.height, 1e-3f)
        assertEquals(1f, f.zoom, 0f)
    }

    @Test
    fun liftedItStandsOutPastTheBarAndEnlarges() {
        val f = frame(lift = 1f)
        assertTrue(f.size.height > 68f)
        assertTrue(f.size.width > f.size.height)
        assertEquals(LiquidLens.ZOOM, f.zoom, 1e-6f)
    }

    @Test
    fun evenAtFullSpeedItKeepsItsShape() {
        val still = frame(lift = 1f)
        val fast = frame(lift = 1f, speed = -500f)
        assertEquals(still.size.width * (1f + LiquidLens.STRETCH), fast.size.width, 1e-2f)
        assertTrue(fast.size.height < still.size.height)
    }

    @Test
    fun foldedItIsARoundDotAndNeverLifts() {
        val f = frame(lift = 1f, fold = 1f)
        assertEquals(f.size.height, f.size.width, 1e-3f)
        assertEquals(0f, f.lift, 0f)
    }
}
