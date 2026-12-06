package io.github.inoshmatheesha.melodix.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.data.library.LibraryRules
import io.github.inoshmatheesha.melodix.core.data.library.Playlists
import io.github.inoshmatheesha.melodix.core.model.Playlist
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.ui.component.CoverCollage
import io.github.inoshmatheesha.melodix.core.ui.component.GlassIconButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillStyle
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.component.TrackMenuFrom
import io.github.inoshmatheesha.melodix.core.ui.component.rememberReorderState
import io.github.inoshmatheesha.melodix.core.ui.component.reorderHandle
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/** Your playlists. "New playlist" first; tap one to open it. */
@Composable
internal fun PlaylistsScreen(onOpen: (Long) -> Unit, viewModel: PlaylistsViewModel = hiltViewModel()) {
    val playlists by viewModel.all.collectAsStateWithLifecycle()
    var creating by rememberSaveable { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Playlist?>(null) }
    var deleting by remember { mutableStateOf<Playlist?>(null) }

    LibraryList(testTag = "screen_playlists") {
        item(key = "title") {
            ScreenTitle(
                title = stringResource(R.string.library_playlists),
                actions = {
                    GlassIconButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.library_new_playlist),
                        onClick = { creating = true },
                        size = 40.dp,
                        modifier = Modifier.testTag("playlists_new"),
                    )
                },
            )
        }
        val list = playlists
        when {
            list == null -> loadingPage()
            list.isEmpty() -> emptyPage(
                Icons.AutoMirrored.Rounded.QueueMusic,
                { stringResource(R.string.library_playlists_empty_title) },
                { stringResource(R.string.library_playlists_empty) },
            ) {
                PillButton(
                    text = stringResource(R.string.library_new_playlist),
                    icon = Icons.Rounded.Add,
                    onClick = { creating = true },
                    style = PillStyle.Filled,
                )
            }
            else -> items(list, key = { it.id }, contentType = { "playlist" }) { playlist ->
                PlaylistRow(
                    playlist = playlist,
                    onOpen = { onOpen(playlist.id) },
                    onPlay = { viewModel.playPlaylist(playlist.id, shuffled = false) },
                    onRename = { renaming = playlist },
                    onDelete = { deleting = playlist },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }

    if (creating) {
        NameDialog(
            title = stringResource(R.string.library_new_playlist),
            initial = LibraryRules.freeName(Playlists.DEFAULT_NAME, playlists.orEmpty().map { it.name }),
            confirm = stringResource(R.string.library_create),
            onConfirm = { name ->
                creating = false
                viewModel.create(name, then = onOpen)
            },
            onDismiss = { creating = false },
        )
    }
    renaming?.let { playlist ->
        NameDialog(
            title = stringResource(R.string.library_rename),
            initial = playlist.name,
            confirm = stringResource(R.string.library_save),
            onConfirm = { name ->
                renaming = null
                viewModel.rename(playlist.id, name)
            },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { playlist ->
        ConfirmDialog(
            title = stringResource(R.string.library_delete_playlist_title),
            body = stringResource(R.string.library_delete_playlist_body, playlist.name),
            confirm = stringResource(R.string.library_delete),
            onConfirm = {
                deleting = null
                viewModel.delete(playlist.id)
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun PlaylistRow(
    playlist: Playlist,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MelodixTheme.spacing
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = spacing.page, vertical = spacing.s)
            .testTag("library_playlist"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        CoverCollage(playlist.covers, Modifier.size(56.dp), cornerRadius = MelodixCorners.Small)
        Column(Modifier.weight(1f)) {
            Text(playlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                pluralStringResource(R.plurals.library_songs, playlist.trackCount, playlist.trackCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        PlaylistMenu(onPlay = onPlay.takeIf { playlist.trackCount > 0 }, onRename = onRename, onDelete = onDelete)
    }
}

/** ⋮ with Play, Rename and Delete. */
@Composable
private fun PlaylistMenu(onPlay: (() -> Unit)?, onRename: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        MoreButton(onClick = { open = true })
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(MelodixCorners.Large),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            if (onPlay != null) {
                MenuItem(stringResource(R.string.library_play), Icons.Rounded.PlayArrow) { open = false; onPlay() }
            }
            MenuItem(stringResource(R.string.library_rename), Icons.Rounded.Edit) { open = false; onRename() }
            MenuItem(stringResource(R.string.library_delete), Icons.Rounded.DeleteOutline) { open = false; onDelete() }
        }
    }
}

@Composable
private fun MenuItem(text: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        onClick = onClick,
    )
}

/** Keys of the song rows; only those can be dragged. */
private const val SONG = "song:"

/**
 * One playlist: its collage, name and length, Play and Shuffle, then its songs. Drag a
 * song by its handle to reorder; ⋮ or a long press opens the song menu (with "Remove
 * from this playlist").
 */
@Composable
internal fun PlaylistScreen(onBack: () -> Unit, viewModel: PlaylistViewModel = hiltViewModel()) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val playing by viewModel.playingId.collectAsStateWithLifecycle()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()

    // Deleted (here or elsewhere): leave the page.
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(playlist) {
        if (playlist != null) seen = true else if (seen) onBack()
    }

    // While a song is dragged the list shows this order; it is saved when the finger lifts.
    val saved = tracks.orEmpty()
    var dragOrder by remember { mutableStateOf<List<Track>?>(null) }
    val shown = dragOrder ?: saved
    val reorder = rememberReorderState(
        listState = listState,
        canReorder = { it is String && it.startsWith(SONG) },
        onSwap = { fromKey, toKey ->
            val order = dragOrder ?: saved
            val from = order.indexOfFirst { SONG + it.id == fromKey }
            val to = order.indexOfFirst { SONG + it.id == toKey }
            if (from >= 0 && to >= 0) {
                dragOrder = order.toMutableList().apply { add(to, removeAt(from)) }
                haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            }
        },
        onDrop = {
            dragOrder?.let { order -> if (order != saved) viewModel.reorder(order.map { it.id }) }
            dragOrder = null
        },
    )

    LibraryList(testTag = "screen_playlist", state = listState) {
        item(key = "title") {
            ScreenTitle(
                title = stringResource(R.string.library_playlist_badge),
                onBack = onBack,
                actions = {
                    PlaylistMenu(onPlay = null, onRename = { renaming = true }, onDelete = { deleting = true })
                },
            )
        }
        val current = playlist
        if (current != null) {
            item(key = "hero", contentType = "hero") {
                PlaylistHero(current, saved, onPlay = { viewModel.play(saved) }, onShuffle = { viewModel.shuffle(saved) })
            }
        }
        when {
            tracks == null -> loadingPage()
            shown.isEmpty() -> item(key = "empty") {
                Text(
                    text = stringResource(R.string.library_playlist_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = MelodixTheme.spacing.page, vertical = MelodixTheme.spacing.xl),
                )
            }
            else -> items(shown, key = { SONG + it.id }, contentType = { "song" }) { track ->
                val key = SONG + track.id
                val dragging = reorder.draggingKey == key
                val reorderLabel = stringResource(R.string.library_reorder)
                LibrarySongRow(
                    track = track,
                    isCurrent = track.id == playing,
                    onPlay = { viewModel.play(saved, saved.indexOfFirst { it.id == track.id }.coerceAtLeast(0)) },
                    from = TrackMenuFrom.Playlist(viewModel.id),
                    modifier = Modifier
                        .zIndex(if (dragging) 1f else 0f)
                        .then(if (dragging) Modifier else Modifier.animateItem())
                        .graphicsLayer {
                            translationY = reorder.offsetOf(key)
                            val lift = if (dragging) 1.02f else 1f
                            scaleX = lift
                            scaleY = lift
                        }
                        .then(
                            if (dragging) {
                                Modifier
                                    .clip(RoundedCornerShape(MelodixCorners.Medium))
                                    .background(MelodixTheme.colors.pressed)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    Icon(
                        Icons.Rounded.DragIndicator,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(40.dp)
                            .padding(8.dp)
                            .semantics { contentDescription = reorderLabel }
                            .reorderHandle(reorder, key)
                            .testTag("playlist_drag"),
                    )
                }
            }
        }
    }

    if (renaming) {
        NameDialog(
            title = stringResource(R.string.library_rename),
            initial = playlist?.name.orEmpty(),
            confirm = stringResource(R.string.library_save),
            onConfirm = {
                renaming = false
                viewModel.rename(it)
            },
            onDismiss = { renaming = false },
        )
    }
    if (deleting) {
        ConfirmDialog(
            title = stringResource(R.string.library_delete_playlist_title),
            body = stringResource(R.string.library_delete_playlist_body, playlist?.name.orEmpty()),
            confirm = stringResource(R.string.library_delete),
            onConfirm = {
                deleting = false
                viewModel.delete()
            },
            onDismiss = { deleting = false },
        )
    }
}

/** The playlist's collage beside its name and length, then Play and Shuffle. */
@Composable
private fun PlaylistHero(playlist: Playlist, tracks: List<Track>, onPlay: () -> Unit, onShuffle: () -> Unit) {
    val spacing = MelodixTheme.spacing
    Column(Modifier.padding(horizontal = spacing.page, vertical = spacing.s)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.l)) {
            CoverCollage(playlist.covers, Modifier.size(128.dp), cornerRadius = MelodixCorners.Large)
            Column(Modifier.weight(1f)) {
                Text(
                    text = playlist.name,
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("playlist_name"),
                )
                Text(
                    text = songsSummary(tracks),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = spacing.xs),
                )
            }
        }
        if (tracks.isNotEmpty()) {
            PlayShuffle(onPlay, onShuffle, Modifier.padding(top = spacing.l))
        }
    }
}
