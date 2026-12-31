package io.github.inoshmatheesha.melodix.feature.home

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.data.home.ArtistCard
import io.github.inoshmatheesha.melodix.core.data.home.DiscoveryRow
import io.github.inoshmatheesha.melodix.core.data.home.HomeFeed
import io.github.inoshmatheesha.melodix.core.data.home.HomeRules
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.ui.component.rememberBuildSteps
import io.github.inoshmatheesha.melodix.core.ui.component.SectionHeader
import io.github.inoshmatheesha.melodix.core.ui.component.ShimmerHost
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding

/**
 * Home, laid out like the old Melodix: For you, Home (quick picks), Because you
 * listened to…, your artists, On repeat, New releases, Trending in Sri Lanka, then
 * the chart and genre rows.
 *
 * The rows come from the Room cache at once; stale ones refresh in the background.
 * A row that is still being fetched shows a skeleton; a row with fewer than
 * [HomeRules.MIN_ROW] items stays hidden, like the old app.
 */
@Composable
internal fun HomeScreen(
    onOpenLiked: () -> Unit,
    onOpenRadio: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val loaded by viewModel.feed.collectAsStateWithLifecycle()
    val opening by viewModel.opening.collectAsStateWithLifecycle()
    val onAir by viewModel.onAir.collectAsStateWithLifecycle()
    val onAirLive by viewModel.onAirLive.collectAsStateWithLifecycle()
    // Before the database answers (a moment), everything is "being fetched".
    val feed = loaded ?: HomeFeed(refreshing = true)

    val topPadding = LocalTopChromePadding.current
    val bottomPadding = LocalBottomChromePadding.current
    val listState = rememberLazyListState()
    val forYouRow = rememberLazyListState()
    val rows = remember { RowStates() }
    // Home is the heaviest page: For you first, then the quick picks, then the rows below.
    val built = rememberBuildSteps(
        steps = 3,
        atOnce = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0,
    )
    // Home is usable once the saved rows are on screen (fresh ones may still be loading
    // behind skeletons). This marks the end of "time to full display" for startup.
    ReportDrawnWhen { loaded != null && built == 3 }

    val discoveryTitles = DiscoveryRow.entries.associateWith { stringResource(it.titleRes) }

    ShimmerHost {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("screen_home"),
            contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding + 16.dp),
        ) {
            item(key = "greeting", contentType = "greeting") {
                GreetingHeader(listState = listState, onAir = onAir, live = onAirLive, onRadio = onOpenRadio)
            }
            item(key = "forYouTitle", contentType = "header") {
                SectionHeader(
                    title = stringResource(R.string.home_for_you),
                    icon = Icons.Rounded.GraphicEq,
                    actions = {
                        RowArrows(forYouRow, onRefresh = { viewModel.refresh(force = true) }, refreshing = feed.refreshing)
                    },
                )
            }
            item(key = "forYou", contentType = "forYou") {
                ForYouRow(
                    state = forYouRow,
                    mixes = feed.mixes,
                    loadingMixes = feed.refreshing,
                    onForYou = viewModel::playForYou,
                    onMix = viewModel::playMix,
                )
            }

            if (built < 2) return@LazyColumn
            item(key = "quickTitle", contentType = "header") {
                SectionHeader(stringResource(R.string.home_quick), icon = Icons.Rounded.Home)
            }
            item(key = "quick", contentType = "quick") {
                QuickPicksGrid(picks = feed.quickPicks, onOpenLiked = onOpenLiked, onPlay = viewModel::playSong)
            }

            if (built < 3) return@LazyColumn
            // The song's name, with "Because you listened to" in a small line above it.
            val becauseOf = feed.becauseOf?.title
            songRowWith(
                key = "because",
                title = { becauseOf ?: stringResource(R.string.home_because) },
                overline = if (becauseOf != null) ({ stringResource(R.string.home_because) }) else null,
                icon = Icons.Rounded.MusicNote,
                tracks = feed.because,
                refreshing = feed.refreshing,
                cardSize = 168.dp,
                rows = rows,
            ) { list, i -> viewModel.playSong(list[i]) }
            artistRow("topArtists", R.string.home_top_artists, Icons.Rounded.Person, feed.topArtists, false, rows, opening, viewModel::playArtist)
            artistRow(
                "similar", R.string.home_similar_artists, Icons.Rounded.AutoAwesome,
                feed.similarArtists, feed.refreshing, rows, opening, viewModel::playArtist,
            )
            songRow("repeat", R.string.home_on_repeat, Icons.Rounded.Repeat, feed.onRepeat, false, 150.dp, rows) {
                list, i -> viewModel.playList(list, i)
            }
            albumRow(feed.newReleases, feed.refreshing, rows, opening, viewModel::playAlbum)
            songRow("trending", R.string.home_trending, Icons.Rounded.LocalFireDepartment, feed.trending, feed.refreshing, 150.dp, rows) {
                list, i -> viewModel.playSong(list[i])
            }
            for (row in DiscoveryRow.entries) {
                songRow(
                    key = "discovery:${row.key}",
                    title = discoveryTitles.getValue(row),
                    icon = row.icon,
                    tracks = feed.discovery[row],
                    refreshing = feed.refreshing,
                    cardSize = 150.dp,
                    rows = rows,
                ) { list, i -> viewModel.playSong(list[i]) }
            }
        }
    }
}

/** The sideways scroll position of every row, so the header arrows can page it. */
private class RowStates {
    private val states = HashMap<String, LazyListState>()
    fun of(key: String): LazyListState = states.getOrPut(key) { LazyListState() }
}

/** What a fetched row shows: its items, a skeleton while fetching, or nothing. */
private enum class RowShows { Items, Skeleton, Nothing }

private fun <T> rowShows(items: List<T>?, refreshing: Boolean): RowShows = when {
    items != null && items.size >= HomeRules.MIN_ROW -> RowShows.Items
    refreshing && items.isNullOrEmpty() -> RowShows.Skeleton
    else -> RowShows.Nothing
}

private fun LazyListScope.rowHeader(
    key: String,
    title: @Composable () -> String,
    icon: ImageVector,
    state: LazyListState,
    overline: (@Composable () -> String)? = null,
) {
    item(key = "${key}Title", contentType = "header") {
        SectionHeader(title = title(), overline = overline?.invoke(), icon = icon, actions = { RowArrows(state) })
    }
}

private fun LazyListScope.songRow(
    key: String,
    title: Int,
    icon: ImageVector,
    tracks: List<Track>?,
    refreshing: Boolean,
    cardSize: Dp,
    rows: RowStates,
    onPlay: (List<Track>, Int) -> Unit,
) = songRowWith(key, { stringResource(title) }, null, icon, tracks, refreshing, cardSize, rows, onPlay)

private fun LazyListScope.songRow(
    key: String,
    title: String,
    icon: ImageVector,
    tracks: List<Track>?,
    refreshing: Boolean,
    cardSize: Dp,
    rows: RowStates,
    onPlay: (List<Track>, Int) -> Unit,
) = songRowWith(key, { title }, null, icon, tracks, refreshing, cardSize, rows, onPlay)

private fun LazyListScope.songRowWith(
    key: String,
    title: @Composable () -> String,
    overline: (@Composable () -> String)?,
    icon: ImageVector,
    tracks: List<Track>?,
    refreshing: Boolean,
    cardSize: Dp,
    rows: RowStates,
    onPlay: (List<Track>, Int) -> Unit,
) {
    val shows = rowShows(tracks, refreshing)
    if (shows == RowShows.Nothing) return
    val state = rows.of(key)
    rowHeader(key, title, icon, state, overline)
    item(key = key, contentType = "songs") {
        if (shows == RowShows.Items && tracks != null) {
            SongCardRow(tracks, cardSize, state) { i -> onPlay(tracks, i) }
        } else {
            CardRowSkeleton(cardSize = cardSize, state = state)
        }
    }
}

private fun LazyListScope.artistRow(
    key: String,
    title: Int,
    icon: ImageVector,
    artists: List<ArtistCard>?,
    refreshing: Boolean,
    rows: RowStates,
    opening: String?,
    onPlay: (String) -> Unit,
) {
    val shows = rowShows(artists, refreshing)
    if (shows == RowShows.Nothing) return
    val state = rows.of(key)
    rowHeader(key, { stringResource(title) }, icon, state)
    item(key = key, contentType = "artists") {
        if (shows == RowShows.Items && artists != null) {
            ArtistRow(artists, opening, state, onPlay)
        } else {
            CardRowSkeleton(cardSize = 120.dp, round = true, state = state)
        }
    }
}

private fun LazyListScope.albumRow(
    albums: List<Collection>?,
    refreshing: Boolean,
    rows: RowStates,
    opening: String?,
    onPlay: (Collection) -> Unit,
) {
    val shows = rowShows(albums, refreshing)
    if (shows == RowShows.Nothing) return
    val state = rows.of("new")
    rowHeader("new", { stringResource(R.string.home_new_releases) }, Icons.Rounded.NewReleases, state)
    item(key = "new", contentType = "albums") {
        if (shows == RowShows.Items && albums != null) {
            AlbumCardRow(albums, opening, state, onPlay)
        } else {
            CardRowSkeleton(cardSize = 150.dp, state = state)
        }
    }
}

/** The title of a chart or genre row. */
private val DiscoveryRow.titleRes: Int
    get() = when (this) {
        DiscoveryRow.TopIndia -> R.string.home_top_india
        DiscoveryRow.Tamil -> R.string.home_tamil
        DiscoveryRow.FreshSinhala -> R.string.home_fresh_sinhala
        DiscoveryRow.GlobalTop -> R.string.home_global
        DiscoveryRow.Bollywood -> R.string.home_bollywood
        DiscoveryRow.Chill -> R.string.home_chill
        DiscoveryRow.Ghazal -> R.string.home_ghazal
    }

/** The icon next to a chart or genre row's title. */
private val DiscoveryRow.icon: ImageVector
    get() = when (this) {
        DiscoveryRow.TopIndia -> Icons.Rounded.TrendingUp
        DiscoveryRow.Tamil -> Icons.Rounded.MusicNote
        DiscoveryRow.FreshSinhala -> Icons.Rounded.Star
        DiscoveryRow.GlobalTop -> Icons.Rounded.Public
        DiscoveryRow.Bollywood -> Icons.Rounded.Favorite
        DiscoveryRow.Chill -> Icons.Rounded.Headphones
        DiscoveryRow.Ghazal -> Icons.Rounded.Album
    }
