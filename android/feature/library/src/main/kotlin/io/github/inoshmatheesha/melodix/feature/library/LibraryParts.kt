package io.github.inoshmatheesha.melodix.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.data.library.LibraryRules
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.ui.component.EmptyState
import io.github.inoshmatheesha.melodix.core.ui.component.LocalTrackMenu
import io.github.inoshmatheesha.melodix.core.ui.component.WarmUpWhenSeen
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixIconButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillStyle
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.component.TrackMenuFrom
import io.github.inoshmatheesha.melodix.core.ui.component.TrackRow
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/** A library page: a list under the search pill and above the tab bar. */
@Composable
internal fun LibraryList(
    testTag: String,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        state = state,
        modifier = modifier
            .fillMaxSize()
            .testTag(testTag),
        contentPadding = PaddingValues(
            top = LocalTopChromePadding.current,
            bottom = LocalBottomChromePadding.current + 16.dp,
        ),
        content = content,
    )
}

/**
 * The top of a song page: the big title, a line like "24 songs · 1 hr 12 min",
 * then Play and Shuffle (when there is something to play).
 */
internal fun LazyListScope.songPageHeader(
    title: @Composable () -> String,
    tracks: List<Track>?,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    item(key = "title", contentType = "title") {
        ScreenTitle(title = title(), onBack = onBack, actions = { actions() })
    }
    if (!tracks.isNullOrEmpty()) {
        item(key = "summary", contentType = "summary") {
            Column(Modifier.padding(horizontal = MelodixTheme.spacing.page)) {
                Text(
                    text = songsSummary(tracks),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PlayShuffle(onPlay, onShuffle, Modifier.padding(top = MelodixTheme.spacing.m, bottom = MelodixTheme.spacing.s))
            }
        }
    }
}

/** Play (filled) and Shuffle side by side. */
@Composable
internal fun PlayShuffle(onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier = Modifier, extra: @Composable () -> Unit = {}) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton(
            text = stringResource(R.string.library_play),
            onClick = onPlay,
            icon = Icons.Rounded.PlayArrow,
            style = PillStyle.Filled,
            modifier = Modifier.testTag("library_play"),
        )
        PillButton(
            text = stringResource(R.string.library_shuffle),
            onClick = onShuffle,
            icon = Icons.Rounded.Shuffle,
            modifier = Modifier.testTag("library_shuffle"),
        )
        extra()
    }
}

/** "24 songs · 1 hr 12 min". */
@Composable
internal fun songsSummary(tracks: List<Track>): String {
    val count = pluralStringResource(R.plurals.library_songs, tracks.size, tracks.size)
    val total = tracks.sumOf { it.durationMs.coerceAtLeast(0) }
    return if (total > 0) "$count · ${formatTotal(total)}" else count
}

/** "1 hr 12 min", "34 min", "45 sec". */
internal fun formatTotal(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes >= 60 -> "${minutes / 60} hr ${minutes % 60} min"
        minutes >= 1 -> "$minutes min"
        else -> "${ms / 1000} sec"
    }
}

/**
 * One song of a library list: tap plays, long press or ⋮ opens the song menu.
 * [trailing] goes before the ⋮ (a drag handle, a time).
 */
@Composable
internal fun LibrarySongRow(
    track: Track,
    isCurrent: Boolean,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    from: TrackMenuFrom = TrackMenuFrom.List,
    subtitle: String = subtitleOf(track),
    trailing: @Composable () -> Unit = {},
) {
    val menu = LocalTrackMenu.current
    WarmUpWhenSeen(track)
    TrackRow(
        title = track.title,
        subtitle = subtitle,
        artwork = track.artworkUrl,
        isCurrent = isCurrent,
        onClick = onPlay,
        onLongClick = { menu.open(track, from) },
        modifier = modifier.testTag("library_song"),
        trailing = {
            trailing()
            MoreButton(onClick = { menu.open(track, from) })
        },
    )
}

/** "Artist · Album" (or just the artist). */
internal fun subtitleOf(track: Track): String =
    listOfNotNull(track.artistLine.takeIf { it.isNotBlank() }, track.album?.takeIf { it.isNotBlank() }).joinToString(" · ")

/** The ⋮ button. */
@Composable
internal fun MoreButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    MelodixIconButton(
        icon = Icons.Rounded.MoreVert,
        contentDescription = stringResource(R.string.library_more),
        onClick = onClick,
        size = 40.dp,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.testTag("library_song_more"),
    )
}

/** A page with nothing in it: a calm card with a monochrome icon, and an optional button. */
internal fun LazyListScope.emptyPage(
    icon: ImageVector,
    title: @Composable () -> String,
    body: @Composable () -> String,
    action: (@Composable () -> Unit)? = null,
) {
    item(key = "empty", contentType = "empty") {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            EmptyState(icon = icon, title = title(), body = body())
            action?.invoke()
        }
    }
}

/** A spinner while the page's list is read. */
internal fun LazyListScope.loadingPage() {
    item(key = "loading", contentType = "loading") {
        Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
        }
    }
}

/** Asks for a playlist name (new playlist, rename). The field is focused with the text selected. */
@Composable
internal fun NameDialog(
    title: String,
    initial: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val clean = LibraryRules.cleanName(value.text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { if (it.text.length <= LibraryRules.MAX_NAME) value = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.library_name_hint)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .testTag("library_name_field"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { clean?.let(onConfirm) },
                enabled = clean != null,
                modifier = Modifier.testTag("library_name_confirm"),
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.library_cancel)) } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

/** "Are you sure?" for things that cannot be undone. */
@Composable
internal fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("library_confirm")) {
                Text(confirm, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.library_cancel)) } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}
