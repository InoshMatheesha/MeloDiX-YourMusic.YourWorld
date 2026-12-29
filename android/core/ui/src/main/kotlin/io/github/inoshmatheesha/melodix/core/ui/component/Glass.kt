package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalHazeState
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/**
 * A frosted-glass container: blurred backdrop (Android 12+), a tint, a soft top
 * highlight and a thin bright rim.
 *
 * @param thick a stronger tint, for sheets with lots of text on them.
 * @param blurBackdrop set false for glass that sits *inside* scrolling content
 * (cards in a list): those get the cheap translucent fill instead of a live blur.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    thick: Boolean = false,
    blurBackdrop: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val glass = MelodixTheme.glass
    val tint = if (thick) glass.thickTint else glass.tint

    Box(
        modifier = modifier
            .clip(shape)
            .glassBackdrop(tint, blurBackdrop)
            .background(glass.highlight)
            .border(width = 0.75.dp, color = glass.edge, shape = shape),
        content = content,
    )
}

/** What shows through glass: the page behind it, blurred and tinted (or just a solid tint). */
@Composable
internal fun Modifier.glassBackdrop(tint: Color, blurBackdrop: Boolean = true): Modifier {
    val glass = MelodixTheme.glass
    val hazeState = LocalHazeState.current
    if (!blurBackdrop || hazeState == null) return background(glass.solidTint)
    // The style block is re-read on every draw, so pausing blur (glass.blurActive)
    // only redraws, it never recomposes.
    val style = remember(glass, tint) {
        HazeBlurStyle {
            blurEnabled(glass.blurActive)
            blurRadius(glass.blurRadius)
            noiseFactor(0.04f)
            colorEffects(listOf(HazeColorEffect.tint(tint)))
            fallbackColorEffect(HazeColorEffect.tint(glass.solidTint))
        }
    }
    return hazeBlur(input = HazeInput.Sources(hazeState), style = style)
}

/**
 * A large rounded glass panel (queue, lyrics, menus). Thick tint, 28dp corners.
 * Menus over busy content pass blurBackdrop = false for the solid, easy-to-read glass.
 */
@Composable
fun GlassSheet(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(MelodixCorners.ExtraLarge),
    blurBackdrop: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassSurface(modifier = modifier, shape = shape, thick = true, blurBackdrop = blurBackdrop) {
        Column(modifier = Modifier.padding(vertical = MelodixTheme.spacing.l), content = content)
    }
}
