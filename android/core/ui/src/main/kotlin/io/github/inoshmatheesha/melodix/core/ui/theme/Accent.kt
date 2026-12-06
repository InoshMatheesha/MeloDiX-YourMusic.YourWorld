package io.github.inoshmatheesha.melodix.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * The colours that carry the accent (buttons, selected tabs, sliders, ...), made from
 * one hue in the same light-on-dark style as the default blue: a pale primary, a dark
 * text colour on it, and a deep container.
 */
object AccentColors {

    /** The hue of the default blue: it gives back the original colours exactly. */
    const val DEFAULT_HUE = 209f

    fun scheme(hue: Float): ColorScheme {
        if (hue == DEFAULT_HUE) return MelodixDarkColorScheme
        val primary = primaryFor(hue)
        val onPrimary = Color.hsl(hue, 0.56f, 0.14f)
        return MelodixDarkColorScheme.copy(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = Color.hsl(hue, 0.79f, 0.31f),
            onPrimaryContainer = Color.hsl(hue, 1f, 0.93f),
            secondary = primary,
            onSecondary = onPrimary,
            inversePrimary = Color.hsl(hue, 0.79f, 0.31f),
            surfaceTint = primary,
        )
    }

    /** The pale accent for [hue] (what MaterialTheme.colorScheme.primary becomes). */
    fun primaryFor(hue: Float): Color =
        if (hue == DEFAULT_HUE) MelodixPalette.Primary else Color.hsl(hue.mod(360f), 1f, 0.84f)

    /**
     * The hue of a cover colour, or null when the colour is too grey to make an
     * accent from (black and white covers keep the fixed accent).
     */
    fun hueOf(color: Color): Float? {
        val r = color.red
        val g = color.green
        val b = color.blue
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val delta = max - min
        val lightness = (max + min) / 2f
        val saturation = if (delta == 0f) 0f else delta / (1f - kotlin.math.abs(2f * lightness - 1f))
        if (saturation < MIN_SATURATION || max < MIN_BRIGHTNESS) return null
        val hue = when (max) {
            r -> 60f * (((g - b) / delta).mod(6f))
            g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        return hue.mod(360f)
    }

    private const val MIN_SATURATION = 0.18f
    private const val MIN_BRIGHTNESS = 0.12f
}
