package io.github.inoshmatheesha.melodix.feature.wrapped.navigation

import androidx.navigation.NavGraphBuilder
import io.github.inoshmatheesha.melodix.core.ui.component.page
import io.github.inoshmatheesha.melodix.feature.wrapped.WrappedRoute as WrappedPage
import kotlinx.serialization.Serializable

/** Route of the Wrapped (listening stats) screen. */
@Serializable
data object WrappedRoute

/** @param onSignIn "Join them" on the invite: offers signing in. */
fun NavGraphBuilder.wrappedScreen(onSignIn: () -> Unit) {
    page<WrappedRoute> { WrappedPage(onSignIn = onSignIn) }
}
