package io.github.inoshmatheesha.melodix.feature.wrapped

import io.github.inoshmatheesha.melodix.core.ui.component.PillStyle
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.data.wrapped.ArtistTotal
import io.github.inoshmatheesha.melodix.core.data.wrapped.TrackStat
import io.github.inoshmatheesha.melodix.core.data.wrapped.WrappedPeriod
import io.github.inoshmatheesha.melodix.core.data.wrapped.WrappedStats
import io.github.inoshmatheesha.melodix.core.data.wrapped.WrappedSummary
import io.github.inoshmatheesha.melodix.core.ui.component.CoverImage
import io.github.inoshmatheesha.melodix.core.ui.component.CoverShape
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSurface
import io.github.inoshmatheesha.melodix.core.ui.component.IconTile
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.component.SegmentedPills
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToLong

/**
 * Wrapped, laid out like the old app's: the period tabs, a hero card with your top
 * song, four stat cards whose numbers count up, then Top tracks and Top artists. It
 * updates while music plays (the player writes the time heard every few seconds).
 */
@Composable
internal fun WrappedRoute(onSignIn: () -> Unit, viewModel: WrappedViewModel = hiltViewModel()) {
    val period by viewModel.period.collectAsStateWithLifecycle()
    val summary by viewModel.summary.collectAsStateWithLifecycle()
    val firstDay by viewModel.firstDay.collectAsStateWithLifecycle()
    val showInvite by viewModel.showInvite.collectAsStateWithLifecycle()
    WrappedScreen(
        period = period,
        summary = summary,
        firstDay = firstDay,
        onPeriod = viewModel::setPeriod,
        onPlay = viewModel::play,
        onReset = viewModel::reset,
        showInvite = showInvite,
        onJoin = onSignIn,
        onNotNow = viewModel::answerInvite,
    )
}

@Composable
internal fun WrappedScreen(
    period: WrappedPeriod,
    summary: WrappedSummary?,
    firstDay: LocalDate?,
    onPeriod: (WrappedPeriod) -> Unit,
    onPlay: (List<io.github.inoshmatheesha.melodix.core.model.Track>, Int) -> Unit,
    onReset: () -> Unit,
    showInvite: Boolean = false,
    onJoin: () -> Unit = {},
    onNotNow: () -> Unit = {},
) {
    val spacing = MelodixTheme.spacing
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    val periods = listOf(
        stringResource(R.string.wrapped_today),
        stringResource(R.string.wrapped_month),
        stringResource(R.string.wrapped_year),
        stringResource(R.string.wrapped_all_time),
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_wrapped"),
        contentPadding = PaddingValues(top = LocalTopChromePadding.current, bottom = LocalBottomChromePadding.current + 16.dp),
    ) {
        item(key = "title", contentType = "title") { ScreenTitle(title = stringResource(R.string.wrapped_title)) }
        item(key = "periods", contentType = "periods") {
            SegmentedPills(
                options = periods,
                selectedIndex = period.ordinal,
                onSelect = { onPeriod(WrappedPeriod.entries[it]) },
                modifier = Modifier
                    .padding(horizontal = spacing.page, vertical = spacing.s)
                    .testTag("wrapped_periods"),
            )
        }
        when {
            summary == null -> Unit
            summary.isEmpty -> item(key = "empty", contentType = "empty") { Empty(period) }
            else -> {
                item(key = "hero", contentType = "hero") {
                    Hero(
                        label = periodLabel(period, firstDay),
                        top = summary.topTracks.firstOrNull(),
                        onPlay = { onPlay(summary.topTracks.map { it.track }, 0) },
                    )
                }
                item(key = "stats", contentType = "stats") { StatGrid(summary) }
                if (showInvite) item(key = "invite", contentType = "invite") { Invite(onJoin, onNotNow, Modifier.animateItem()) }
                panel(
                    key = "tracks",
                    title = { stringResource(R.string.wrapped_top_tracks) },
                    rows = summary.topTracks,
                    rowKey = { "track:" + it.track.id },
                ) { index, stat ->
                    RankRow(
                        rank = index + 1,
                        artwork = stat.track.artworkUrl,
                        round = false,
                        title = stat.track.title,
                        meta = stat.track.artistLine,
                        count = pluralStringResource(R.plurals.wrapped_plays, stat.plays, stat.plays),
                        onClick = { onPlay(summary.topTracks.map { it.track }, index) },
                        tag = "wrapped_track",
                    )
                }
                panel(
                    key = "artists",
                    title = { stringResource(R.string.wrapped_top_artists) },
                    rows = summary.topArtists,
                    rowKey = { "artist:" + it.name.lowercase() },
                ) { index, artist ->
                    RankRow(
                        rank = index + 1,
                        artwork = artist.artworkUrl,
                        round = true,
                        title = artist.name,
                        meta = WrappedStats.formatListening(artist.listenedMs),
                        count = pluralStringResource(R.plurals.wrapped_plays, artist.plays, artist.plays),
                        onClick = { onPlay(artist.tracks, 0) },
                        tag = "wrapped_artist",
                    )
                }
                item(key = "reset", contentType = "reset") {
                    Box(Modifier.fillMaxWidth().padding(top = spacing.xl), contentAlignment = Alignment.Center) {
                        PillButton(
                            text = stringResource(R.string.wrapped_reset),
                            onClick = { confirmReset = true },
                            modifier = Modifier.testTag("wrapped_reset"),
                        )
                    }
                }
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.wrapped_reset_title)) },
            text = { Text(stringResource(R.string.wrapped_reset_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    onReset()
                }) { Text(stringResource(R.string.wrapped_reset_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.wrapped_cancel)) } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

/** The one invite to sign in, where it means something: under the numbers of this phone only. */
@Composable
private fun Invite(onJoin: () -> Unit, onNotNow: () -> Unit, modifier: Modifier = Modifier) {
    val spacing = MelodixTheme.spacing
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.page, vertical = spacing.s)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, Color.White.copy(alpha = 0.07f), shape)
            .padding(18.dp)
            .testTag("wrapped_invite"),
    ) {
        Text(stringResource(R.string.wrapped_invite_title), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.wrapped_invite_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton(stringResource(R.string.wrapped_invite_no), onNotNow, Modifier.weight(1f).testTag("wrapped_invite_no"))
            PillButton(stringResource(R.string.wrapped_invite_yes), onJoin, Modifier.weight(1f).testTag("wrapped_invite_yes"), style = PillStyle.Filled)
        }
    }
}

/** "Today · Saturday 6 December", "December 2026", "2026", "Since March 2026". */
@Composable
private fun periodLabel(period: WrappedPeriod, firstDay: LocalDate?): String {
    val today = remember { LocalDate.now() }
    return when (period) {
        WrappedPeriod.Today -> stringResource(R.string.wrapped_period_today, today.format(DateTimeFormatter.ofPattern("EEEE d MMMM")))
        WrappedPeriod.Month -> today.format(DateTimeFormatter.ofPattern("MMMM yyyy"))
        WrappedPeriod.Year -> today.year.toString()
        WrappedPeriod.AllTime -> firstDay?.let {
            stringResource(R.string.wrapped_period_since, it.format(DateTimeFormatter.ofPattern("MMMM yyyy")))
        } ?: stringResource(R.string.wrapped_all_time)
    }
}

/**
 * The hero: the period on top, then your top song with its cover, on the old app's
 * glow (the accent from the top left, a deeper tone from the bottom right).
 */
@Composable
private fun Hero(label: String, top: TrackStat?, onPlay: () -> Unit) {
    val spacing = MelodixTheme.spacing
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.page, vertical = spacing.s)
            .clip(shape)
            .background(colors.surfaceContainer)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(colors.primary.copy(alpha = 0.34f), Color.Transparent),
                        center = Offset.Zero,
                        radius = size.maxDimension * 0.9f,
                    ),
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(colors.tertiaryContainer.copy(alpha = 0.5f), Color.Transparent),
                        center = Offset(size.width, size.height),
                        radius = size.maxDimension * 0.8f,
                    ),
                )
            }
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
            .clickable(enabled = top != null, onClick = onPlay)
            .padding(22.dp)
            .testTag("wrapped_hero"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = label.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = MaterialTheme.typography.labelSmall.letterSpacing * 1.6f),
                color = colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.wrapped_top_song),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (top != null) {
                Text(
                    text = top.track.title,
                    style = MaterialTheme.typography.headlineMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = top.track.artistLine,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = pluralStringResource(R.plurals.wrapped_plays, top.plays, top.plays) +
                        " · " + WrappedStats.formatListening(top.listenedMs),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                )
            }
        }
        if (top != null) {
            Spacer(Modifier.width(16.dp))
            CoverImage(
                model = top.track.artworkUrl,
                contentDescription = null,
                shape = CoverShape.Square,
                cornerRadius = MelodixCorners.Large,
                modifier = Modifier.size(104.dp),
            )
        }
    }
}

/** Tracks played, Time listened, Unique tracks, Unique artists: two by two. */
@Composable
private fun StatGrid(summary: WrappedSummary) {
    val spacing = MelodixTheme.spacing
    Column(
        modifier = Modifier.padding(horizontal = spacing.page, vertical = spacing.s),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(summary.plays.toLong(), { it.toString() }, stringResource(R.string.wrapped_stat_plays), Modifier.weight(1f))
            StatCard(summary.listenedMs, WrappedStats::formatListening, stringResource(R.string.wrapped_stat_time), Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(summary.uniqueTracks.toLong(), { it.toString() }, stringResource(R.string.wrapped_stat_tracks), Modifier.weight(1f))
            StatCard(summary.uniqueArtists.toLong(), { it.toString() }, stringResource(R.string.wrapped_stat_artists), Modifier.weight(1f))
        }
    }
}

@Composable
private fun StatCard(value: Long, format: (Long) -> String, label: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, Color.White.copy(alpha = 0.07f), shape)
            .padding(horizontal = 18.dp, vertical = 16.dp)
            .testTag("wrapped_stat"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CountUp(
            value = value,
            format = format,
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
        )
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
    }
}

/**
 * A number that counts up to [value] (and on from there when it grows, as music plays).
 * The count runs on a soft spring; with reduce motion it just shows the number.
 */
@Composable
private fun CountUp(value: Long, format: (Long) -> String, style: TextStyle) {
    val reduced = MelodixTheme.motion.reduced
    val shown = remember { Animatable(0f) }
    LaunchedEffect(value, reduced) {
        if (reduced) {
            shown.snapTo(value.toFloat())
        } else {
            shown.animateTo(value.toFloat(), spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessVeryLow))
        }
    }
    Text(text = format(shown.value.roundToLong()), style = style, maxLines = 1)
}

/** A titled card holding a ranked list, item by item (so rows move when the order changes). */
private fun <T> LazyListScope.panel(
    key: String,
    title: @Composable () -> String,
    rows: List<T>,
    rowKey: (T) -> String,
    row: @Composable (Int, T) -> Unit,
) {
    if (rows.isEmpty()) return
    item(key = "$key:title", contentType = "panelTitle") {
        Text(
            text = title(),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = MelodixTheme.spacing.page, end = MelodixTheme.spacing.page, top = 22.dp, bottom = 6.dp),
        )
    }
    itemsIndexed(rows, key = { _, item -> "$key:" + rowKey(item) }, contentType = { _, _ -> "rankRow" }) { index, item ->
        Box(Modifier.animateItem()) { row(index, item) }
    }
}

/** A row of a top list: rank, cover, title, a detail line and the play count. */
@Composable
private fun RankRow(
    rank: Int,
    artwork: String?,
    round: Boolean,
    title: String,
    meta: String,
    count: String,
    onClick: () -> Unit,
    tag: String,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = MelodixTheme.spacing.page, vertical = 7.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = rank.toString(),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            color = colors.outline,
            textAlign = TextAlign.End,
            modifier = Modifier.width(22.dp),
        )
        Spacer(Modifier.width(12.dp))
        CoverImage(
            model = artwork,
            contentDescription = null,
            shape = if (round) CoverShape.Round else CoverShape.Square,
            cornerRadius = 9.dp,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = colors.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        Text(count, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = colors.primary)
    }
}

/** Nothing counted in this period yet. */
@Composable
private fun Empty(period: WrappedPeriod) {
    val spacing = MelodixTheme.spacing
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.page, vertical = spacing.l)
            .testTag("wrapped_empty"),
        shape = RoundedCornerShape(MelodixCorners.ExtraLarge),
        blurBackdrop = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.m),
        ) {
            IconTile(Icons.Rounded.AutoAwesome, size = 56.dp)
            Text(stringResource(R.string.wrapped_empty_title), style = MaterialTheme.typography.headlineSmall)
            Text(
                text = stringResource(if (period == WrappedPeriod.Today) R.string.wrapped_empty_today else R.string.wrapped_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
