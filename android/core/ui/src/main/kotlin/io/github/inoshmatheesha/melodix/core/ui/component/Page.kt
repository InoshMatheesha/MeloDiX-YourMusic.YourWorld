package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable

/**
 * Registers a page (use instead of `composable`). Every page is drawn on the app
 * background, so while one page slides over another (see MelodixAppShell) neither
 * shows through the other.
 */
inline fun <reified T : Any> NavGraphBuilder.page(
    noinline content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) {
    composable<T> { entry ->
        val scope = this
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { scope.content(entry) }
    }
}
