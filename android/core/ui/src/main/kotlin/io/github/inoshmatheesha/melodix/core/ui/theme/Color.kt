package io.github.inoshmatheesha.melodix.core.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Raw colours, taken from the old Melodix CSS variables (--md-sys-color-*).
 * Screens should use MaterialTheme.colorScheme or MelodixTheme.colors, not these directly.
 */
object MelodixPalette {
    val Background = Color(0xFF121214)
    val SurfaceBright = Color(0xFF38383A)
    val SurfaceContainerLowest = Color(0xFF0D0E0F)
    val SurfaceContainerLow = Color(0xFF1A1B1E)
    val SurfaceContainer = Color(0xFF1E1F22)
    val SurfaceContainerHigh = Color(0xFF28292C)
    val SurfaceContainerHighest = Color(0xFF333438)

    val Primary = Color(0xFFAED8FF)
    val OnPrimary = Color(0xFF0F2236)
    val PrimaryContainer = Color(0xFF103A8C)
    val OnPrimaryContainer = Color(0xFFD9E8FF)
    val SecondaryContainer = Color(0xFF4A4458)
    val OnSecondaryContainer = Color(0xFFE8DEF8)
    val TertiaryContainer = Color(0xFF633B48)
    val Error = Color(0xFFF2B8B5)
    val OnError = Color(0xFF601410)

    val OnSurface = Color(0xFFE6E6E8)
    val OnSurfaceVariant = Color(0xFFCAC4D0)
    val Outline = Color(0xFF938F99)
    val OutlineVariant = Color(0xFF49454F)

    /** The logo tile's blue gradient (launcher icon). */
    val LogoBlueStart = Color(0xFF2F7BFF)
    val LogoBlueEnd = Color(0xFF58C4FF)
}

/** Material 3 dark scheme for Melodix. */
internal val MelodixDarkColorScheme = darkColorScheme(
    primary = MelodixPalette.Primary,
    onPrimary = MelodixPalette.OnPrimary,
    primaryContainer = MelodixPalette.PrimaryContainer,
    onPrimaryContainer = MelodixPalette.OnPrimaryContainer,
    secondary = MelodixPalette.Primary,
    onSecondary = MelodixPalette.OnPrimary,
    secondaryContainer = MelodixPalette.SecondaryContainer,
    onSecondaryContainer = MelodixPalette.OnSecondaryContainer,
    tertiaryContainer = MelodixPalette.TertiaryContainer,
    error = MelodixPalette.Error,
    onError = MelodixPalette.OnError,
    background = MelodixPalette.Background,
    onBackground = MelodixPalette.OnSurface,
    surface = MelodixPalette.Background,
    onSurface = MelodixPalette.OnSurface,
    surfaceVariant = MelodixPalette.SurfaceContainerHigh,
    onSurfaceVariant = MelodixPalette.OnSurfaceVariant,
    surfaceDim = MelodixPalette.Background,
    surfaceBright = MelodixPalette.SurfaceBright,
    surfaceContainerLowest = MelodixPalette.SurfaceContainerLowest,
    surfaceContainerLow = MelodixPalette.SurfaceContainerLow,
    surfaceContainer = MelodixPalette.SurfaceContainer,
    surfaceContainerHigh = MelodixPalette.SurfaceContainerHigh,
    surfaceContainerHighest = MelodixPalette.SurfaceContainerHighest,
    outline = MelodixPalette.Outline,
    outlineVariant = MelodixPalette.OutlineVariant,
)

/** Extra colours Material 3 has no slot for. */
@Immutable
data class MelodixExtraColors(
    /** Icon tile fill: neutral grey (white at 10%), with a white icon on top. */
    val tile: Color = Color.White.copy(alpha = 0.10f),
    /** Thin divider lines on cards (white at 9%). */
    val hairline: Color = Color.White.copy(alpha = 0.09f),
    /** Card fill on the page background (white at 6%). */
    val card: Color = Color.White.copy(alpha = 0.06f),
    /** Pressed highlight (white at 12%). */
    val pressed: Color = Color.White.copy(alpha = 0.12f),
    /** Skeleton placeholder base colour. */
    val skeleton: Color = Color.White.copy(alpha = 0.07f),
)
