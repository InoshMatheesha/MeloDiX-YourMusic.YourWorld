package io.github.inoshmatheesha.melodix.feature.search.navigation

import androidx.navigation.NavGraphBuilder
import io.github.inoshmatheesha.melodix.core.ui.component.page
import io.github.inoshmatheesha.melodix.feature.search.SearchRoute as SearchScreenRoute
import kotlinx.serialization.Serializable

/** Route of the Search screen (opened from the search pill). */
@Serializable
data object SearchRoute

fun NavGraphBuilder.searchScreen() {
    page<SearchRoute> { SearchScreenRoute() }
}
