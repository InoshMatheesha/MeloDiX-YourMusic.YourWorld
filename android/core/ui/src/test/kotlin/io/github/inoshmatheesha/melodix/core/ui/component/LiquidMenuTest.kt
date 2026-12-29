package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The liquid menu: a drop at the button when closed, an egg on the way, the panel when open. */
class LiquidMenuTest {

    private val menu = Rect(16f, 16f, 276f, 416f)
    private val anchor = Offset(235f, 500f)

    private fun frame(lead: Float, follow: Float) =
        LiquidMenuShape.frame(lead, follow, menu, anchor, drop = 22f, corner = 28f)

    @Test
    fun closedItIsADropAtTheButton() {
        val f = frame(0f, 0f)
        assertEquals(anchor, f.rect.center)
        assertEquals(44f, f.rect.width, 1e-3f)
        assertEquals(22f, f.radiusX, 1e-3f)
    }

    @Test
    fun openItIsExactlyThePanel() {
        val f = frame(1f, 1f)
        assertEquals(menu, f.rect)
        assertEquals(28f, f.radiusX, 1e-3f)
        assertEquals(28f, f.topRadius, 1e-3f)
        assertEquals(28f, f.bottomRadius, 1e-3f)
    }

    @Test
    fun onTheWayItIsAnEggThatNeverFoldsOver() {
        var step = 0f
        while (step <= 1f) {
            val f = frame(lead = minOf(1.05f, step * 1.3f), follow = step)
            assertTrue(f.rect.width > 0f && f.rect.height > 0f)
            assertTrue(f.radiusX * 2f <= f.rect.width + 1e-2f)
            assertTrue(f.topRadius + f.bottomRadius <= f.rect.height + 1e-2f)
            step += 0.02f
        }
        val early = frame(0.4f, 0.25f)
        assertTrue(early.bottomRadius > early.topRadius)
    }
}
