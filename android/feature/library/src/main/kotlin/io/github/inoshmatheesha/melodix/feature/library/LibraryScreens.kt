package io.github.inoshmatheesha.melodix.feature.library

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.model.DownloadState
import io.github.inoshmatheesha.melodix.core.ui.component.CoverImage
import io.github.inoshmatheesha.melodix.core.ui.component.CoverShape
import io.github.inoshmatheesha.melodix.core.ui.component.GlassIconButton
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixIconButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillStyle
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.component.TrackRow
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

/** Liked songs, the latest liked first. */
@Composable
internal fun LikedScreen(viewModel: LikedViewModel = hiltViewModel()) {
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val playing by viewModel.playingId.collectAsStateWithLifecycle()
    LibraryList(testTag = "screen_liked") {
        val list = songs
        songPageHeader(
            title = { stringResource(R.string.library_liked) },
            tracks = list,
            onPlay = { viewModel.play(list.orEmpty()) },
            onShuffle = { viewModel.shuffle(list.orEmpty()) },
        )
        when {
            list == null -> loadingPage()
            list.isEmpty() -> emptyPage(
                Icons.Rounded.FavoriteBorder,
                { stringResource(R.string.library_liked_empty_title) },
                { stringResource(R.string.library_liked_empty) },
            )
            else -> itemsIndexed(list, key = { _, t -> t.id }, contentType = { _, _ -> "song" }) { i, track ->
                LibrarySongRow(track, track.id == playing, onPlay = { viewModel.play(list, i) }, modifier = Modifier.animateItem())
            }
        }
    }
}

/** The phone's own music. Asks for the audio permission first. */
@Composable
internal fun LocalFilesScreen(viewModel: LocalFilesViewModel = hiltViewModel()) {
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val allowed by viewModel.hasPermission.collectAsStateWithLifecycle()
    val playing by viewModel.playingId.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Asked once and refused twice, Android stops showing the prompt: then the button opens Settings.
    var asked by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        asked = true
        viewModel.refresh()
    }
    // Back from Settings (or anywhere): look again.
    LifecycleResumeEffect(Unit) {
        if (!allowed) viewModel.refresh()
        onPauseOrDispose { }
    }

    LibraryList(testTag = "screen_local") {
        val list = songs
        songPageHeader(
            title = { stringResource(R.string.library_local) },
            tracks = list,
            onPlay = { viewModel.play(list.orEmpty()) },
            onShuffle = { viewModel.shuffle(list.orEmpty()) },
            actions = {
                if (allowed) {
                    GlassIconButton(Icons.Rounded.Refresh, stringResource(R.string.library_refresh), viewModel::refresh, size = 40.dp)
                }
            },
        )
        when {
            !allowed -> emptyPage(
                Icons.Rounded.Folder,
                { stringResource(R.string.library_local_permission_title) },
                { stringResource(R.string.library_local_permission) },
            ) {
                PillButton(
                    text = stringResource(if (asked) R.string.library_local_settings else R.string.library_local_allow),
                    style = PillStyle.Filled,
                    onClick = {
                        if (asked) {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        } else {
                            ask.launch(viewModel.permission)
                        }
                    },
                    modifier = Modifier.testTag("local_allow"),
                )
            }
            list == null -> loadingPage()
            list.isEmpty() -> emptyPage(
                Icons.Rounded.Folder,
                { stringResource(R.string.library_local_empty_title) },
                { stringResource(R.string.library_local_empty) },
            )
            else -> itemsIndexed(list, key = { _, t -> t.id }, contentType = { _, _ -> "song" }) { i, track ->
                LibrarySongRow(track, track.id == playing, onPlay = { viewModel.play(list, i) })
            }
        }
    }
}

/** Downloads: finished ones play offline; running ones show their progress. */
@Composable
internal fun DownloadsScreen(viewModel: DownloadsViewModel = hiltViewModel()) {
    val all by viewModel.all.collectAsStateWithLifecycle()
    val playing by viewModel.playingId.collectAsStateWithLifecycle()
    LibraryList(testTag = "screen_downloads") {
        val list = all
        val done = list.orEmpty().filter { it.state == DownloadState.Done }.map { it.track }
        songPageHeader(
            title = { stringResource(R.string.library_downloads) },
            tracks = done,
            onPlay = { viewModel.play(done) },
            onShuffle = { viewModel.shuffle(done) },
        )
        when {
            list == null -> loadingPage()
            list.isEmpty() -> emptyPage(
                Icons.Rounded.CloudDownload,
                { stringResource(R.string.library_downloads_empty_title) },
                { stringResource(R.string.library_downloads_empty) },
            )
            else -> items(list, key = { it.track.id }, contentType = { "download" }) { download ->
                val track = download.track
                val subtitle = when (download.state) {
                    DownloadState.Done -> subtitleOf(track)
                    DownloadState.Running -> stringResource(R.string.library_download_progress, (download.progress * 100).toInt())
                    DownloadState.Queued -> stringResource(R.string.library_download_waiting)
                    DownloadState.Failed -> stringResource(R.string.library_download_failed)
                }
                LibrarySongRow(
                    track = track,
                    isCurrent = track.id == playing,
                    onPlay = { viewModel.tap(download) },
                    subtitle = subtitle,
                    modifier = Modifier.animateItem(),
                ) {
                    when (download.state) {
                        DownloadState.Running -> CircularProgressIndicator(
                            progress = { download.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                        )
                        DownloadState.Queued -> Icon(
                            Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        DownloadState.Failed -> Icon(
                            Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                        DownloadState.Done -> Unit
                    }
                }
            }
        }
    }
}

/** Albums you played. Tap plays the album; ⋮ removes it from here. */
@Composable
internal fun AlbumsScreen(viewModel: AlbumsViewModel = hiltViewModel()) {
    val albums by viewModel.all.collectAsStateWithLifecycle()
    val opening by viewModel.opening.collectAsStateWithLifecycle()
    LibraryList(testTag = "screen_albums") {
        item(key = "title") { ScreenTitle(title = stringResource(R.string.library_albums)) }
        val list = albums
        when {
            list == null -> loadingPage()
            list.isEmpty() -> emptyPage(
                Icons.Rounded.Album,
                { stringResource(R.string.library_albums_empty_title) },
                { stringResource(R.string.library_albums_empty) },
            )
            else -> items(list, key = { it.id }, contentType = { "album" }) { album ->
                TrackRow(
                    title = album.title,
                    subtitle = album.subtitle.orEmpty(),
                    artwork = album.artworkUrl,
                    onClick = { viewModel.playAlbum(album) },
                    modifier = Modifier.animateItem().testTag("library_album"),
                    trailing = {
                        if (opening == album.id) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        }
                        MelodixIconButton(
                            icon = Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.library_remove),
                            onClick = { viewModel.remove(album) },
                            size = 40.dp,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        }
    }
}

/** History: what you listened to, day by day, with the time of each listen. */
@Composable
internal fun HistoryScreen(viewModel: HistoryViewModel = hiltViewModel()) {
    val days by viewModel.days.collectAsStateWithLifecycle()
    val playing by viewModel.playingId.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val timeFormat = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val today = remember { LocalDate.now() }
    val dayFormat = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }

    LibraryList(testTag = "screen_history") {
        val list = days
        item(key = "title") {
            ScreenTitle(
                title = stringResource(R.string.library_history),
                actions = {
                    if (!list.isNullOrEmpty()) {
                        PillButton(
                            text = stringResource(R.string.library_clear),
                            onClick = { confirmClear = true },
                            modifier = Modifier.testTag("history_clear"),
                        )
                    }
                },
            )
        }
        when {
            list == null -> loadingPage()
            list.isEmpty() -> emptyPage(
                Icons.Rounded.History,
                { stringResource(R.string.library_history_empty_title) },
                { stringResource(R.string.library_history_empty) },
            )
            else -> list.forEach { day ->
                item(key = "day:${day.day}", contentType = "day") {
                    Text(
                        text = when (day.day) {
                            today -> stringResource(R.string.library_today)
                            today.minusDays(1) -> stringResource(R.string.library_yesterday)
                            else -> day.day.format(dayFormat)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(
                            start = MelodixTheme.spacing.page,
                            top = MelodixTheme.spacing.l,
                            bottom = MelodixTheme.spacing.xs,
                        ),
                    )
                }
                items(day.entries, key = { "play:${it.playedAt}:${it.track.id}" }, contentType = { "song" }) { entry ->
                    LibrarySongRow(
                        track = entry.track,
                        isCurrent = entry.track.id == playing,
                        onPlay = { viewModel.playOne(entry.track) },
                        subtitle = listOf(entry.track.artistLine, timeFormat.format(Date(entry.playedAt))).filter { it.isNotBlank() }.joinToString(" · "),
                    )
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.library_clear_history_title),
            body = stringResource(R.string.library_clear_history_body),
            confirm = stringResource(R.string.library_clear),
            onConfirm = {
                confirmClear = false
                viewModel.clear()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

/** Your artists: the ones you like and play most. Tap plays your songs by them. */
@Composable
internal fun ArtistsScreen(viewModel: ArtistsViewModel = hiltViewModel()) {
    val artists by viewModel.artists.collectAsStateWithLifecycle()
    LibraryList(testTag = "screen_artists") {
        item(key = "title") { ScreenTitle(title = stringResource(R.string.library_artists)) }
        val list = artists
        when {
            list == null -> loadingPage()
            list.isEmpty() -> emptyPage(
                Icons.Rounded.Person,
                { stringResource(R.string.library_artists_empty_title) },
                { stringResource(R.string.library_artists_empty) },
            )
            else -> items(list, key = { it.name.lowercase() }, contentType = { "artist" }) { artist ->
                val stats = listOfNotNull(
                    artist.liked.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.library_artist_stats_liked, it, it) },
                    artist.plays.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.library_artist_stats_plays, it, it) },
                ).joinToString(" · ")
                ArtistRow(
                    name = artist.name,
                    stats = stats,
                    artwork = artist.tracks.firstOrNull()?.artworkUrl,
                    onClick = { viewModel.play(artist.tracks) },
                )
            }
        }
    }
}

@Composable
private fun ArtistRow(name: String, stats: String, artwork: String?, onClick: () -> Unit) {
    val spacing = MelodixTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = spacing.page, vertical = spacing.s)
            .testTag("library_artist"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        Box(Modifier.size(52.dp)) {
            CoverImage(artwork, null, Modifier.size(52.dp), shape = CoverShape.Round)
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text(stats, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
