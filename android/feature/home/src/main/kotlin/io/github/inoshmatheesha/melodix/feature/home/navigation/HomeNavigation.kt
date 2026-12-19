package io.github.inoshmatheesha.melodix.feature.home.navigation

import androidx.navigation.NavGraphBuilder
import io.github.inoshmatheesha.melodix.core.ui.component.page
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
    page<HomeRoute> { HomeScreen(onOpenLiked = onOpenLiked, onOpenRadio = onOpenRadio) }
}

/** @param onBack leaves Radio. */
fun NavGraphBuilder.radioScreen(onBack: () -> Unit) {
    page<RadioRoute> { RadioScreen(onBack = onBack) }
}
