package io.github.inoshmatheesha.melodix.core.ui.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tab bar's water drop: one tab at rest; longer and thinner while it moves. */
class LiquidDropTest {

    private val tab = 100f

    @Test
    fun atRestItCoversExactlyTheSelectedTab() {
        val shape = LiquidDrop.shape(left = 2f, right = 2f, tabPx = tab)
        assertEquals(200f, shape.x, 0f)
        assertEquals(100f, shape.width, 0f)
        assertEquals(1f, shape.heightScale, 0f)
        assertEquals(0f, shape.stretch, 0f)
    }

    @Test
    fun stretchedItReachesBothTabsAndGetsThinner() {
        // Front edge already on tab 1, back edge still on tab 0.
        val shape = LiquidDrop.shape(left = 0f, right = 1f, tabPx = tab)
        assertEquals(0f, shape.x, 0f)
        assertEquals(200f, shape.width, 0f)
        assertTrue(shape.heightScale < 1f)
    }

    @Test
    fun itNeverGetsThinnerThanTheLimit() {
        val shape = LiquidDrop.shape(left = 0f, right = 4f, tabPx = tab)
        assertEquals(1f, shape.stretch, 0f)
        assertEquals(1f - LiquidDrop.THIN, shape.heightScale, 1e-6f)
    }

    @Test
    fun crossedEdgesWhileWobblingStillMakeOneDrop() {
        val crossed = LiquidDrop.shape(left = 1.1f, right = 0.9f, tabPx = tab)
        val same = LiquidDrop.shape(left = 0.9f, right = 1.1f, tabPx = tab)
        assertEquals(same, crossed)
        assertTrue(crossed.width >= tab)
    }
}
