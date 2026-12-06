package io.github.inoshmatheesha.melodix.feature.home.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.github.inoshmatheesha.melodix.feature.home.HomeScreen
import kotlinx.serialization.Serializable

/** Route of the Home page (always the first tab). */
@Serializable
data object HomeRoute

/** @param onOpenLiked opens the Liked songs page (the first tile of the "Home" grid). */
fun NavGraphBuilder.homeScreen(onOpenLiked: () -> Unit) {
    composable<HomeRoute> { HomeScreen(onOpenLiked = onOpenLiked) }
}
