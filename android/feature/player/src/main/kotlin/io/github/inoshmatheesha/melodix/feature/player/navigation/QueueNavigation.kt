package io.github.inoshmatheesha.melodix.feature.player.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.github.inoshmatheesha.melodix.feature.player.QueueScreen
import kotlinx.serialization.Serializable

/** Route of the Queue page. (Now Playing is not a page: it is a layer over the app, see NowPlayingLayer.) */
@Serializable
data object QueueRoute

fun NavGraphBuilder.queueScreen() {
    composable<QueueRoute> { QueueScreen() }
}
