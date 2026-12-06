package io.github.inoshmatheesha.melodix.feature.search

import io.github.inoshmatheesha.melodix.core.ui.component.TrackMenuFrom
import io.github.inoshmatheesha.melodix.core.ui.component.LocalTrackMenu
import io.github.inoshmatheesha.melodix.core.ui.component.WarmUpWhenSeen
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.model.Artist
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.ui.component.CoverImage
import io.github.inoshmatheesha.melodix.core.ui.component.CoverShape
import io.github.inoshmatheesha.melodix.core.ui.component.EmptyState
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixIconButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.SectionHeader
import io.github.inoshmatheesha.melodix.core.ui.component.SegmentedPills
import io.github.inoshmatheesha.melodix.core.ui.component.ShimmerHost
import io.github.inoshmatheesha.melodix.core.ui.component.SkeletonBox
import io.github.inoshmatheesha.melodix.core.ui.component.TrackRow
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.core.ui.component.pressScale

private val CardSize = 148.dp

/** The results part of Search, for the submitted query. */
internal fun LazyListScope.searchResults(
    state: SearchUiState,
    onRetry: () -> Unit,
    onFilter: (SearchFilter) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onPlayCollection: (Collection) -> Unit,
) {
    when (val results = state.results) {
        null -> Unit
        ResultsState.Loading -> loadingRows()
        ResultsState.Failed -> item(key = "failed", contentType = "message") {
            Message(
                icon = Icons.Rounded.CloudOff,
                title = stringResource(R.string.search_error_title),
                body = stringResource(R.string.search_error_body),
                action = stringResource(R.string.search_retry),
                onAction = onRetry,
            )
        }
        is ResultsState.Ready -> {
            val found = results.results
            when {
                found.isEmpty && results.stillLoading -> loadingRows()
                found.isEmpty -> item(key = "nothing", contentType = "message") {
                    Message(
                        icon = Icons.Rounded.SearchOff,
                        title = stringResource(R.string.search_no_results_title),
                        body = stringResource(R.string.search_no_results_body),
                    )
                }
                else -> {
                    item(key = "chips", contentType = "chips") {
                        SegmentedPills(
                            options = listOf(
                                stringResource(R.string.search_filter_all),
                                stringResource(R.string.search_filter_songs),
                                stringResource(R.string.search_filter_artists),
                                stringResource(R.string.search_filter_albums),
                            ),
                            selectedIndex = state.filter.ordinal,
                            onSelect = { onFilter(SearchFilter.entries[it]) },
                            modifier = Modifier.padding(
                                horizontal = MelodixTheme.spacing.page,
                                vertical = MelodixTheme.spacing.s,
                            ),
                        )
                    }
                    val songs = found.songs.distinctBy { it.id }
                    when (state.filter) {
                        SearchFilter.All -> {
                            found.artists.firstOrNull()?.let { top ->
                                item(key = "topArtist", contentType = "topArtist") { TopArtist(top) }
                            }
                            collectionRow("albums", R.string.search_albums, found.albums, state.openingId, onPlayCollection)
                            songRows(songs, state.playingId, onPlayTrack)
                            collectionRow("playlists", R.string.search_playlists, found.playlists, state.openingId, onPlayCollection)
                        }
                        SearchFilter.Songs -> songRows(songs, state.playingId, onPlayTrack, withHeader = false)
                        SearchFilter.Artists -> items(found.artists, key = { "artist:${it.id}" }, contentType = { "artist" }) {
                            ArtistRow(it)
                        }
                        SearchFilter.Albums -> items(found.albums, key = { "albumRow:${it.id}" }, contentType = { "track" }) { album ->
                            TrackRow(
                                title = album.title,
                                subtitle = album.subtitle.orEmpty(),
                                artwork = album.artworkUrl,
                                onClick = { onPlayCollection(album) },
                                trailing = if (state.openingId == album.id) {
                                    { Spinner() }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                    if (results.stillLoading && state.filter == SearchFilter.All) loadingRows(count = 2)
                }
            }
        }
    }
}

private fun LazyListScope.songRows(
    songs: List<Track>,
    playingId: String?,
    onPlay: (Track) -> Unit,
    withHeader: Boolean = true,
) {
    if (songs.isEmpty()) return
    if (withHeader) {
        item(key = "songsTitle", contentType = "header") { SectionHeader(stringResource(R.string.search_songs)) }
    }
    items(songs, key = { "song:${it.id}" }, contentType = { "track" }) { track ->
        val menu = LocalTrackMenu.current
        WarmUpWhenSeen(track)
        TrackRow(
            title = track.title,
            subtitle = track.artistLine,
            artwork = track.artworkUrl,
            isCurrent = track.id == playingId,
            onClick = { onPlay(track) },
            // Long press: the song menu (play next, like, add to a playlist, download).
            onLongClick = { menu.open(track, TrackMenuFrom.List) },
            modifier = Modifier.testTag("search_song"),
            trailing = if (track.durationMs > 0) {
                {
                    Text(
                        text = formatDuration(track.durationMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                null
            },
        )
    }
}

private fun LazyListScope.collectionRow(
    key: String,
    title: Int,
    collections: List<Collection>,
    openingId: String?,
    onPlay: (Collection) -> Unit,
) {
    if (collections.isEmpty()) return
    item(key = "${key}Title", contentType = "header") { SectionHeader(stringResource(title)) }
    item(key = "${key}Row", contentType = "cardRow") {
        val spacing = MelodixTheme.spacing
        LazyRow(
            contentPadding = PaddingValues(horizontal = spacing.page),
            horizontalArrangement = Arrangement.spacedBy(spacing.l),
        ) {
            items(collections, key = { it.id }, contentType = { "card" }) { collection ->
                CollectionCard(collection, opening = collection.id == openingId, onClick = { onPlay(collection) })
            }
        }
    }
}

@Composable
private fun CollectionCard(collection: Collection, opening: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .width(CardSize)
            .pressScale(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            CoverImage(
                model = collection.artworkUrl,
                contentDescription = null,
                cornerRadius = MelodixCorners.Large,
                modifier = Modifier.size(CardSize),
            )
            if (opening) Spinner()
        }
        Text(
            text = collection.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = MelodixTheme.spacing.s),
        )
        collection.subtitle?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The best matching artist, large, at the top (like the old app's artist card). Artist pages come in M5. */
@Composable
private fun TopArtist(artist: Artist) {
    val spacing = MelodixTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.page, vertical = spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.l),
    ) {
        CoverImage(
            model = artist.artworkUrl,
            contentDescription = null,
            shape = CoverShape.Round,
            modifier = Modifier.size(76.dp),
        )
        Column {
            Text(artist.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = stringResource(R.string.search_artist),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ArtistRow(artist: Artist) {
    val spacing = MelodixTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(horizontal = spacing.page, vertical = spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        CoverImage(
            model = artist.artworkUrl,
            contentDescription = null,
            shape = CoverShape.Round,
            modifier = Modifier.size(52.dp),
        )
        Text(artist.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A one-line row with an icon and an optional trailing button (recent searches, suggestions). */
@Composable
internal fun TextRow(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: ImageVector? = null,
    trailingLabel: String? = null,
    onTrailing: (() -> Unit)? = null,
) {
    val spacing = MelodixTheme.spacing
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(start = spacing.page, end = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.l),
    ) {
        Icon(icon, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailingIcon != null && onTrailing != null) {
            MelodixIconButton(
                icon = trailingIcon,
                contentDescription = trailingLabel,
                onClick = onTrailing,
                size = 40.dp,
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

/** Placeholder song rows while results load. */
private fun LazyListScope.loadingRows(count: Int = 8) {
    item(key = "loading", contentType = "loading") {
        val spacing = MelodixTheme.spacing
        ShimmerHost {
            Column(modifier = Modifier.testTag("search_loading")) {
                repeat(count) {
                    Row(
                        modifier = Modifier.padding(horizontal = spacing.page, vertical = spacing.s),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.m),
                    ) {
                        SkeletonBox(modifier = Modifier.size(48.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SkeletonBox(modifier = Modifier.width(180.dp).height(14.dp), shape = CircleShape)
                            SkeletonBox(modifier = Modifier.width(110.dp).height(12.dp), shape = CircleShape)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(icon: ImageVector, title: String, body: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = MelodixTheme.spacing.xxxl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyState(icon = icon, title = title, body = body)
        if (action != null && onAction != null) {
            PillButton(text = action, onClick = onAction, modifier = Modifier.padding(top = MelodixTheme.spacing.l))
        }
    }
}

@Composable
private fun Spinner(size: Dp = 28.dp) {
    CircularProgressIndicator(
        modifier = Modifier.size(size),
        strokeWidth = 3.dp,
        color = Color.White,
        trackColor = Color.White.copy(alpha = 0.2f),
    )
}

/** 215000 ms -> "3:35"; an hour or more -> "1:02:03". */
internal fun formatDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
