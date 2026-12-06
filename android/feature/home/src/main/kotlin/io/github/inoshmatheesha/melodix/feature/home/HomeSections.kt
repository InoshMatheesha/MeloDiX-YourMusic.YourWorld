package io.github.inoshmatheesha.melodix.feature.home

import io.github.inoshmatheesha.melodix.core.ui.component.TrackMenuFrom
import io.github.inoshmatheesha.melodix.core.ui.component.LocalTrackMenu
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.data.home.ArtistCard
import io.github.inoshmatheesha.melodix.core.data.home.Mix
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.ui.component.CoverImage
import io.github.inoshmatheesha.melodix.core.ui.component.CoverShape
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixIconButton
import io.github.inoshmatheesha.melodix.core.ui.component.SkeletonBox
import io.github.inoshmatheesha.melodix.core.ui.component.pressScale
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixPalette
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.launch
import io.github.inoshmatheesha.melodix.core.ui.R as UiR

/** Size of the big cards in "For you". */
private val ForYouCardSize = 196.dp

/** One cell of the "Home" quick picks grid. */
private val QuickCellWidth = 168.dp
private val QuickCellHeight = 68.dp
private val QuickGap = 10.dp

/**
 * Refresh (optional) and previous/next arrows on the right of a section header.
 * The arrows page the section's row sideways, like the old app. The refresh button
 * spins while Home is fetching.
 */
@Composable
internal fun RowScope.RowArrows(state: LazyListState, onRefresh: (() -> Unit)? = null, refreshing: Boolean = false) {
    val scope = rememberCoroutineScope()
    val motion = MelodixTheme.motion
    fun page(direction: Int) = scope.launch {
        val width = state.layoutInfo.viewportSize.width
        state.animateScrollBy(direction * width * 0.8f, motion.gentle())
    }
    if (onRefresh != null) {
        // The spin runs only while fetching, so an idle Home asks for no frames.
        val angle = if (refreshing) {
            rememberInfiniteTransition(label = "refresh").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
                label = "angle",
            )
        } else {
            null
        }
        MelodixIconButton(
            icon = Icons.Rounded.Refresh,
            contentDescription = stringResource(R.string.home_refresh),
            onClick = onRefresh,
            size = 40.dp,
            modifier = Modifier
                .graphicsLayer { rotationZ = angle?.value ?: 0f }
                .testTag("home_refresh"),
        )
    }
    MelodixIconButton(
        icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
        contentDescription = stringResource(R.string.home_previous),
        onClick = { page(-1) },
        size = 40.dp,
        modifier = Modifier
            .alpha(if (state.canScrollBackward) 1f else 0.35f)
            .clip(CircleShape)
            .background(MelodixTheme.colors.card),
    )
    MelodixIconButton(
        icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = stringResource(R.string.home_next),
        onClick = { page(1) },
        size = 40.dp,
        modifier = Modifier
            .padding(start = 6.dp)
            .alpha(if (state.canScrollForward) 1f else 0.35f)
            .clip(CircleShape)
            .background(MelodixTheme.colors.card),
    )
}

/** "For you": the blue For you card, then today's Daily Mixes (skeletons while they are made). */
@Composable
internal fun ForYouRow(
    state: LazyListState,
    mixes: List<Mix>,
    loadingMixes: Boolean,
    onForYou: () -> Unit,
    onMix: (Mix) -> Unit,
) {
    val spacing = MelodixTheme.spacing
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = spacing.page),
        horizontalArrangement = Arrangement.spacedBy(spacing.l),
    ) {
        item(key = "forYouCard") { ForYouCard(onForYou) }
        if (mixes.isEmpty() && loadingMixes) {
            items(3, key = { "mixSkeleton$it" }) { MixSkeleton() }
        } else {
            items(mixes, key = { it.title }) { mix -> MixCard(mix, onClick = { onMix(mix) }) }
            // No mixes yet (they need some listening): a card says so, instead of an
            // empty half row. Tapping it plays For you meanwhile.
            if (mixes.isEmpty()) item(key = "mixesSoon") { MixesSoonCard(onForYou) }
        }
    }
}

@Composable
private fun ForYouCard(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .width(ForYouCardSize)
            .pressScale(interaction)
            .clickable(interaction, indication = null, onClick = onClick)
            .testTag("home_for_you"),
    ) {
        Box(
            modifier = Modifier
                .size(ForYouCardSize)
                .clip(RoundedCornerShape(MelodixCorners.Large))
                .background(Brush.linearGradient(listOf(MelodixPalette.LogoBlueStart, MelodixPalette.LogoBlueEnd))),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(UiR.drawable.ic_launcher_foreground),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        }
        CardText(stringResource(R.string.home_for_you), stringResource(R.string.home_for_you_subtitle))
    }
}

/** A Daily Mix: a 2×2 collage of its covers, its name and its artists. */
@Composable
private fun MixCard(mix: Mix, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .width(ForYouCardSize)
            .pressScale(interaction)
            .clickable(interaction, indication = null, onClick = onClick)
            .testTag("home_mix"),
    ) {
        Column(
            modifier = Modifier
                .size(ForYouCardSize)
                .clip(RoundedCornerShape(MelodixCorners.Large)),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            val covers = mix.covers
            repeat(2) { row ->
                Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(2) { col ->
                        // Fewer than four covers: they repeat round the collage.
                        CoverImage(
                            model = covers.getOrNull((row * 2 + col) % covers.size.coerceAtLeast(1)),
                            contentDescription = null,
                            cornerRadius = 2.dp,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                }
            }
        }
        CardText(mix.title, mix.artists.joinToString(", "))
    }
}

/**
 * Where the Daily Mixes will be: a quiet 2×2 collage of empty tiles, the same shape as
 * a real mix, with a sparkle in the middle.
 */
@Composable
private fun MixesSoonCard(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val tile = MelodixTheme.colors.card
    Column(
        modifier = Modifier
            .width(ForYouCardSize)
            .pressScale(interaction)
            .clickable(interaction, indication = null, onClick = onClick)
            .testTag("home_mixes_soon"),
    ) {
        Box(
            modifier = Modifier
                .size(ForYouCardSize)
                .clip(RoundedCornerShape(MelodixCorners.Large))
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(MelodixCorners.Large)),
            contentAlignment = Alignment.Center,
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(2) { row ->
                    Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        repeat(2) { col ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    // Lighter towards the top left, like light on glass.
                                    .background(tile.copy(alpha = tile.alpha * (1.6f - (row + col) * 0.45f))),
                            )
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(28.dp))
            }
        }
        CardText(stringResource(R.string.home_mixes_soon), stringResource(R.string.home_mixes_soon_subtitle))
    }
}

/** A Daily Mix placeholder: a 2×2 cover collage and two text lines. */
@Composable
private fun MixSkeleton() {
    Column(modifier = Modifier.width(ForYouCardSize)) {
        Column(
            modifier = Modifier
                .size(ForYouCardSize)
                .clip(RoundedCornerShape(MelodixCorners.Large)),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            repeat(2) {
                Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    SkeletonBox(Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(2.dp))
                    SkeletonBox(Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(2.dp))
                }
            }
        }
        TextSkeleton(ForYouCardSize)
    }
}

/** Title and subtitle under a card; centred under round artist photos. */
@Composable
private fun CardText(title: String, subtitle: String, centered: Boolean = false) {
    val align = if (centered) TextAlign.Center else TextAlign.Start
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize * 0.78f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = align,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = MelodixTheme.spacing.m),
    )
    if (subtitle.isNotEmpty()) {
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = align,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * "Home": up to three rows of quick picks that scroll sideways. Liked songs is
 * always the first tile; the rest are the songs you listened to last.
 */
@Composable
internal fun QuickPicksGrid(picks: List<Track>, onOpenLiked: () -> Unit, onPlay: (Track) -> Unit) {
    val spacing = MelodixTheme.spacing
    val count = 1 + picks.size
    val rows = count.coerceIn(1, 3)
    val columns = (count + rows - 1) / rows
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // Few tiles: they grow to fill the width, so the right side is never left empty.
        // Many tiles: the usual width, and the next column peeks in from the right.
        val gap = QuickGap + 2.dp
        val fill = (maxWidth - spacing.page * 2 - gap * (columns - 1)) / columns
        val cellWidth = maxOf(QuickCellWidth, fill)
        LazyHorizontalGrid(
            rows = GridCells.Fixed(rows),
            modifier = Modifier
                .fillMaxWidth()
                .height(QuickCellHeight * rows + QuickGap * (rows - 1)),
            contentPadding = PaddingValues(horizontal = spacing.page),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(QuickGap),
        ) {
            item(key = "liked") { LikedSongsCell(cellWidth, onOpenLiked) }
            items(picks, key = { it.id }) { track -> QuickPickCell(track, cellWidth, onClick = { onPlay(track) }) }
        }
    }
}

@Composable
private fun QuickCell(width: Dp, modifier: Modifier = Modifier, cover: @Composable () -> Unit, text: @Composable () -> Unit) {
    Row(
        modifier = modifier
            .width(width)
            .height(QuickCellHeight)
            .clip(RoundedCornerShape(MelodixCorners.Medium))
            .background(MelodixTheme.colors.card),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(QuickCellHeight)) { cover() }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = MelodixTheme.spacing.m),
            verticalArrangement = Arrangement.Center,
        ) { text() }
    }
}

@Composable
private fun LikedSongsCell(width: Dp, onClick: () -> Unit) {
    QuickCell(
        width = width,
        modifier = Modifier
            .clip(RoundedCornerShape(MelodixCorners.Medium))
            .clickable(onClick = onClick)
            .testTag("home_liked"),
        cover = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Favorite, contentDescription = null, modifier = Modifier.size(30.dp))
            }
        },
        text = {
            Text(
                text = stringResource(R.string.home_liked_songs),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
private fun QuickPickCell(track: Track, width: Dp, onClick: () -> Unit) {
    QuickCell(
        width = width,
        modifier = Modifier
            .clip(RoundedCornerShape(MelodixCorners.Medium))
            .clickable(onClick = onClick)
            .testTag("home_quick"),
        cover = {
            CoverImage(track.artworkUrl, contentDescription = null, cornerRadius = 0.dp, modifier = Modifier.fillMaxSize())
        },
        text = {
            Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = track.artistLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/** A sideways row of song cards (square cover, title, artist). */
@Composable
internal fun SongCardRow(tracks: List<Track>, cardSize: Dp, state: LazyListState, onPlay: (index: Int) -> Unit) {
    val spacing = MelodixTheme.spacing
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = spacing.page),
        horizontalArrangement = Arrangement.spacedBy(spacing.l),
    ) {
        itemsIndexed(tracks, key = { i, t -> "$i:${t.id}" }) { index, track ->
            val menu = LocalTrackMenu.current
            MediaCard(
                cover = track.artworkUrl,
                title = track.title,
                subtitle = track.artistLine,
                size = cardSize,
                onClick = { onPlay(index) },
                onLongClick = { menu.open(track, TrackMenuFrom.List) },
                tag = "home_song",
            )
        }
    }
}

/** A sideways row of album cards; the one being opened shows a spinner. */
@Composable
internal fun AlbumCardRow(albums: List<Collection>, opening: String?, state: LazyListState, onPlay: (Collection) -> Unit) {
    val spacing = MelodixTheme.spacing
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = spacing.page),
        horizontalArrangement = Arrangement.spacedBy(spacing.l),
    ) {
        items(albums, key = { it.id }) { album ->
            MediaCard(
                cover = album.artworkUrl,
                title = album.title,
                subtitle = album.subtitle?.let { stringResource(R.string.home_album_by, it) }
                    ?: stringResource(R.string.home_album),
                size = 150.dp,
                busy = opening == album.id,
                onClick = { onPlay(album) },
                tag = "home_album",
            )
        }
    }
}

/** A sideways row of round artist photos with names; tapping one plays their songs. */
@Composable
internal fun ArtistRow(artists: List<ArtistCard>, opening: String?, state: LazyListState, onPlay: (String) -> Unit) {
    val spacing = MelodixTheme.spacing
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = spacing.page),
        horizontalArrangement = Arrangement.spacedBy(spacing.l),
    ) {
        items(artists, key = { it.name.lowercase() }) { artist ->
            MediaCard(
                cover = artist.imageUrl,
                title = artist.name,
                subtitle = "",
                size = 120.dp,
                round = true,
                busy = opening == "artist:${artist.name}",
                onClick = { onPlay(artist.name) },
                tag = "home_artist",
            )
        }
    }
}

/** The old app's card: cover (square or round), title and subtitle; springs when pressed. */
@Composable
private fun MediaCard(
    cover: String?,
    title: String,
    subtitle: String,
    size: Dp,
    onClick: () -> Unit,
    tag: String,
    round: Boolean = false,
    busy: Boolean = false,
    /** Long press (songs only): the song menu. */
    onLongClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = if (round) CircleShape else RoundedCornerShape(MelodixCorners.Large)
    Column(
        modifier = Modifier
            .width(size)
            .pressScale(interaction)
            .combinedClickable(interaction, indication = null, onLongClick = onLongClick, onClick = onClick)
            .testTag(tag),
        horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Box(contentAlignment = Alignment.Center) {
            CoverImage(
                model = cover,
                contentDescription = null,
                shape = if (round) CoverShape.Round else CoverShape.Square,
                cornerRadius = MelodixCorners.Large,
                modifier = Modifier.size(size),
            )
            if (busy) {
                Box(
                    modifier = Modifier
                        .size(size)
                        .clip(shape)
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp), color = Color.White, strokeWidth = 3.dp)
                }
            }
        }
        CardText(title, subtitle, centered = round)
    }
}

/** Two placeholder text lines under a card. */
@Composable
internal fun TextSkeleton(cardWidth: Dp) {
    SkeletonBox(
        modifier = Modifier
            .padding(top = MelodixTheme.spacing.m)
            .width(cardWidth * 0.6f)
            .height(16.dp),
        shape = CircleShape,
    )
    SkeletonBox(
        modifier = Modifier
            .padding(top = 6.dp)
            .width(cardWidth * 0.8f)
            .height(13.dp),
        shape = CircleShape,
    )
}
