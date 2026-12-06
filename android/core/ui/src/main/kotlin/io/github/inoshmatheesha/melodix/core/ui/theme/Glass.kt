package io.github.inoshmatheesha.melodix.core.ui.theme

import android.os.Build
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * The "glass" look of bars, the mini player and sheets (from the old --mx-glass CSS).
 *
 * Real background blur is used only on Android 12+ (RenderEffect). Everywhere else,
 * and while a heavy list is being scrolled or dragged, glass falls back to a solid
 * translucent colour, which costs almost nothing to draw.
 */
@Stable
class MelodixGlass internal constructor(
    /** True on Android 12+ where RenderEffect blur exists. */
    val blurSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
) {
    // A counter, so several lists can pause blur at the same time.
    private var pauseCount by mutableIntStateOf(0)

    /** Whether glass should blur right now. Read inside draw code: changes redraw, not recompose. */
    val blurActive: Boolean get() = blurSupported && pauseCount == 0

    /** Call when a heavy scroll/drag starts; pair every call with [resumeBlur]. */
    fun pauseBlur() {
        pauseCount++
    }

    fun resumeBlur() {
        if (pauseCount > 0) pauseCount--
    }

    val blurRadius = 24.dp

    /** Tint over the blurred backdrop (surface-container at 60% / 78%). */
    val tint = MelodixPalette.SurfaceContainer.copy(alpha = 0.60f)
    val thickTint = MelodixPalette.SurfaceContainer.copy(alpha = 0.78f)

    /** Used when there is no blur: almost solid, so text on top stays readable. */
    val solidTint = MelodixPalette.SurfaceContainer.copy(alpha = 0.94f)

    /** Soft light from the top edge. */
    val highlight: Brush = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.075f),
        0.6f to Color.White.copy(alpha = 0.015f),
        1f to Color.Transparent,
    )

    /** Thin bright rim around glass shapes. */
    val edge = Color.White.copy(alpha = 0.11f)
}
