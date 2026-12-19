package io.github.inoshmatheesha.melodix.feature.wrapped.navigation

import androidx.navigation.NavGraphBuilder
import io.github.inoshmatheesha.melodix.core.ui.component.page
import io.github.inoshmatheesha.melodix.feature.wrapped.WrappedRoute as WrappedPage
import kotlinx.serialization.Serializable

/** Route of the Wrapped (listening stats) screen. */
@Serializable
data object WrappedRoute

fun NavGraphBuilder.wrappedScreen() {
    page<WrappedRoute> { WrappedPage() }
}
