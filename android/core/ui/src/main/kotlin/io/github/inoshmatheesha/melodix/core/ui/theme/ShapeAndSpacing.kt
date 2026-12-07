package io.github.inoshmatheesha.melodix.core.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Corner radius scale from the old CSS (--md-shape-corner-*). */
object MelodixCorners {
    val ExtraSmall = 4.dp
    val Small = 8.dp
    val Medium = 12.dp
    val Large = 16.dp
    val ExtraLarge = 28.dp
}

internal val MelodixShapes = Shapes(
    extraSmall = RoundedCornerShape(MelodixCorners.ExtraSmall),
    small = RoundedCornerShape(MelodixCorners.Small),
    medium = RoundedCornerShape(MelodixCorners.Medium),
    large = RoundedCornerShape(MelodixCorners.Large),
    extraLarge = RoundedCornerShape(MelodixCorners.ExtraLarge),
)

/** Spacing scale. `page` is the left/right padding of every screen. */
@Immutable
data class MelodixSpacing(
    val xxs: Dp = 2.dp,
    val xs: Dp = 4.dp,
    val s: Dp = 8.dp,
    val m: Dp = 12.dp,
    val l: Dp = 16.dp,
    val xl: Dp = 20.dp,
    val xxl: Dp = 24.dp,
    val xxxl: Dp = 32.dp,
    val page: Dp = 16.dp,
    /** Gap between the stacked bottom pieces (mini player, tab bar). */
    val chromeGap: Dp = 8.dp,
)

/** Sizes of the floating bottom pieces, shared by the shell and the screens. */
object MelodixChrome {
    val TabBarHeight = 68.dp
    val MiniPlayerHeight = 60.dp
    val SearchBarHeight = 52.dp
    val SideInset = 16.dp

    /** The search pill never gets wider than this (phones held sideways, tablets). */
    val SearchBarMaxWidth = 600.dp

    /** Held sideways, the tab bar gets this wide at most and the mini player sits beside it. */
    val SideTabBarMaxWidth = 460.dp
}
