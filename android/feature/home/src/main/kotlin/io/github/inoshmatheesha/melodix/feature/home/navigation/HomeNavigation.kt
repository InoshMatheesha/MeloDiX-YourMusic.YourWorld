package io.github.inoshmatheesha.melodix.feature.home.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.github.inoshmatheesha.melodix.feature.home.HomeScreen
import io.github.inoshmatheesha.melodix.feature.home.radio.RadioScreen
import kotlinx.serialization.Serializable

/** Route of the Home page (always the first tab). */
@Serializable
data object HomeRoute

/** Radio, opened from the On-air button next to Home's greeting (not a tab). */
@Serializable
data object RadioRoute

/**
 * @param onOpenLiked opens the Liked songs page (the first tile of the "Home" grid).
 * @param onOpenRadio opens [RadioRoute].
 */
fun NavGraphBuilder.homeScreen(onOpenLiked: () -> Unit, onOpenRadio: () -> Unit) {
    composable<HomeRoute> { HomeScreen(onOpenLiked = onOpenLiked, onOpenRadio = onOpenRadio) }
}

/** @param onBack leaves Radio. */
fun NavGraphBuilder.radioScreen(onBack: () -> Unit) {
    composable<RadioRoute> { RadioScreen(onBack = onBack) }
}
