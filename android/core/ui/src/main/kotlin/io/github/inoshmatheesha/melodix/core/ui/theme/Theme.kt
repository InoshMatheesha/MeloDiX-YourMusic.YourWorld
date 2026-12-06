package io.github.inoshmatheesha.melodix.core.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState

// Created once: a new instance in a static local would recompose the whole tree.
private val DefaultSpacing = MelodixSpacing()
private val DefaultExtraColors = MelodixExtraColors()

private val LocalSpacing = staticCompositionLocalOf { DefaultSpacing }
private val LocalMotion = staticCompositionLocalOf { MelodixMotion(reduced = false) }
private val LocalGlass = staticCompositionLocalOf { MelodixGlass() }
private val LocalExtraColors = staticCompositionLocalOf { DefaultExtraColors }

/**
 * The backdrop that glass surfaces blur. The app shell marks its screen content
 * with Modifier.hazeSource(state) and provides the state here. Null = no blur.
 */
val LocalHazeState = staticCompositionLocalOf<HazeState?> { null }

/**
 * How much room the floating bottom pieces (tab bar + mini player) take, including
 * the system navigation bar. Screens add it as bottom padding so the last item can
 * scroll above the bar.
 */
val LocalBottomChromePadding = staticCompositionLocalOf<Dp> { 0.dp }

/**
 * How much room the fixed search pill at the top takes, including the status bar.
 * Screens add it as top padding so their first item starts below the pill.
 */
val LocalTopChromePadding = staticCompositionLocalOf<Dp> { 0.dp }

/**
 * How far the top search pill has tucked away while scrolling (0 = shown, 1 = gone).
 * Read it while drawing (it changes every frame of a scroll), e.g. for Home's small
 * sticky title that takes the pill's place.
 */
val LocalTopChromeCollapse = staticCompositionLocalOf<() -> Float> { { 0f } }

/** Shortcuts to the Melodix-specific theme values: MelodixTheme.spacing, .motion, ... */
object MelodixTheme {
    val spacing: MelodixSpacing
        @Composable @ReadOnlyComposable get() = LocalSpacing.current
    val motion: MelodixMotion
        @Composable @ReadOnlyComposable get() = LocalMotion.current
    val glass: MelodixGlass
        @Composable @ReadOnlyComposable get() = LocalGlass.current
    val colors: MelodixExtraColors
        @Composable @ReadOnlyComposable get() = LocalExtraColors.current
}

/**
 * Wrap the whole app in this. Melodix is dark-only for the MVP.
 *
 * @param reduceMotion turns every animation into an instant change. Defaults to the
 * system "Remove animations" setting; the app's own setting can force it on.
 * @param accentHue the accent colour's hue (Settings > Theme); the default is the
 * original Melodix blue.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MelodixTheme(
    reduceMotion: Boolean = rememberSystemReduceMotion(),
    accentHue: Float = AccentColors.DEFAULT_HUE,
    content: @Composable () -> Unit,
) {
    val motion = remember(reduceMotion) { MelodixMotion(reduceMotion) }
    val glass = remember { MelodixGlass() }
    // A new accent recolours the whole app once (it is not animated frame by frame,
    // which would redraw every screen for every frame).
    val colors = remember(accentHue) { AccentColors.scheme(accentHue) }
    MaterialTheme(
        colorScheme = colors,
        typography = MelodixTypography,
        shapes = MelodixShapes,
        motionScheme = MotionScheme.expressive(),
    ) {
        CompositionLocalProvider(
            // Text and icons default to light-on-dark everywhere (not only inside a Surface).
            LocalContentColor provides MelodixPalette.OnSurface,
            LocalSpacing provides DefaultSpacing,
            LocalMotion provides motion,
            LocalGlass provides glass,
            LocalExtraColors provides DefaultExtraColors,
            content = content,
        )
    }
}
