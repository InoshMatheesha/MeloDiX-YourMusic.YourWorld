package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.ui.component.EmptyState
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/** The Queue page (a tab): the same queue as the card in Now Playing, as a full page. */
@Composable
internal fun QueueScreen(viewModel: PlayerViewModel = hiltViewModel()) {
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val padding = PaddingValues(
        top = LocalTopChromePadding.current,
        bottom = LocalBottomChromePadding.current + 16.dp,
    )
    val pageModifier = Modifier
        .fillMaxSize()
        .testTag("screen_queue")

    if (queue.current == null) {
        LazyColumn(modifier = pageModifier, contentPadding = padding) {
            item(key = "title") { ScreenTitle(title = stringResource(R.string.queue_title)) }
            item(key = "empty") {
                EmptyState(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    title = stringResource(R.string.queue_empty_title),
                    body = stringResource(R.string.queue_empty_body),
                )
            }
        }
        return
    }

    QueueList(
        queue = queue,
        isPlaying = state.isPlaying,
        onPlayUpNext = viewModel::playUpNext,
        onMove = viewModel::moveUpNext,
        onRemove = viewModel::removeUpNext,
        positionMs = viewModel::positionMs,
        durationMs = viewModel::durationMs,
        modifier = pageModifier,
        contentPadding = padding,
        header = {
            item(key = "header", contentType = "header") {
                QueueHeader(upNextCount = queue.upNext.size, onClear = viewModel::clearUpNext, big = true)
            }
        },
    )
}
