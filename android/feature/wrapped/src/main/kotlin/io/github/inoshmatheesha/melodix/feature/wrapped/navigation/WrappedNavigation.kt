package io.github.inoshmatheesha.melodix.feature.wrapped.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.github.inoshmatheesha.melodix.feature.wrapped.WrappedRoute as WrappedPage
import kotlinx.serialization.Serializable

/** Route of the Wrapped (listening stats) screen. */
@Serializable
data object WrappedRoute

fun NavGraphBuilder.wrappedScreen() {
    composable<WrappedRoute> { WrappedPage() }
}
