package io.github.inoshmatheesha.melodix.core.ui.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tab bar's lens: a round bubble at rest, a slightly bigger round when lifted, always inside the bar. */
class LiquidLensTest {

    private fun frame(
        position: Float = 0f,
        lift: Float = 0f,
        speed: Float = 0f,
        pop: Float = 0f,
        barHeight: Float = 68f,
        fold: Float = 0f,
    ) = LiquidLens.frame(position, lift, speed, pop, tab = 74f, inset = 4f, barHeight = barHeight, dp = 1f, fold = fold)

    @Test
    fun atRestItIsARoundBubbleInTheMiddleOfItsTab() {
        val f = frame(position = 2f)
        assertEquals(4f + 2.5f * 74f, f.centerX, 1e-3f)
        assertEquals(55f, f.size.width, 1e-3f)
        assertEquals(55f, f.size.height, 1e-3f)
        assertEquals(1f, f.zoom, 0f)
    }

    @Test
    fun liftedItIsALittleBiggerStillRoundAndInsideTheBar() {
        val f = frame(lift = 1f)
        assertEquals(63f, f.size.width, 1e-3f)
        assertEquals(63f, f.size.height, 1e-3f)
        assertEquals(1.15f, f.zoom, 1e-6f)
    }

    @Test
    fun inTheLowBarOfAScrolledPageItKeepsItsMargin() {
        assertEquals(48f, frame(barHeight = 56f).size.height, 1e-3f)
        assertTrue(frame(barHeight = 56f, lift = 1f).size.height < 56f)
    }

    @Test
    fun evenAtFullSpeedItKeepsItsShape() {
        val still = frame(lift = 1f)
        val fast = frame(lift = 1f, speed = -500f)
        assertEquals(still.size.width * (1f + LiquidLens.STRETCH), fast.size.width, 1e-2f)
        assertTrue(fast.size.height < still.size.height)
    }

    @Test
    fun theBounceOnlyShowsOnceItIsDown() {
        assertTrue(frame(pop = 0.1f).size.width > 55f)
        assertTrue(frame(pop = 0.1f).size.height < 55f)
        assertEquals(63f, frame(pop = 0.1f, lift = 1f).size.width, 1e-3f)
    }

    @Test
    fun foldedItIsARoundDotAndNeverLifts() {
        val f = frame(lift = 1f, barHeight = 56f, fold = 1f)
        assertEquals(f.size.height, f.size.width, 1e-3f)
        assertEquals(0f, f.lift, 0f)
    }

    @Test
    fun onlyTheLabelUnderTheGlassMakesRoom() {
        assertEquals(1f, LiquidLens.over(2f, 2), 0f)
        assertEquals(0f, LiquidLens.over(2f, 1), 0f)
        assertEquals(0f, LiquidLens.over(2f, 3), 0f)
    }
}
