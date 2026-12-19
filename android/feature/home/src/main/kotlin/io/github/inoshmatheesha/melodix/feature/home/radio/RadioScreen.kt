package io.github.inoshmatheesha.melodix.feature.home.radio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Mood
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.data.radio.RadioDial
import io.github.inoshmatheesha.melodix.core.data.radio.Station
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.ui.component.CoverImage
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.component.SectionHeader
import io.github.inoshmatheesha.melodix.core.ui.component.SegmentedPills
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.feature.home.R
import kotlinx.coroutines.delay

/** Where the dial rests before anything was tuned: Sinhala Hits. */
private const val HOME_FREQUENCY = 94.3f

/**
 * Radio, opened from the On-air button on Home: the tuner (an FM dial), the station
 * on air with its steering, then every station in rows.
 */
@Composable
internal fun RadioScreen(onBack: () -> Unit, viewModel: RadioViewModel = hiltViewModel()) {
    val lineup by viewModel.lineup.collectAsStateWithLifecycle()
    val onAir by viewModel.onAir.collectAsStateWithLifecycle()
    val tuning by viewModel.tuning.collectAsStateWithLifecycle()
    val track by viewModel.track.collectAsStateWithLifecycle()
    val live by viewModel.playing.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val stations = remember(lineup) { lineup?.all.orEmpty() }
    // Where the needle rests: the station on air, else the last one picked.
    var dial by rememberSaveable { mutableFloatStateOf(onAir?.frequency ?: HOME_FREQUENCY) }
    LaunchedEffect(onAir?.id) { onAir?.let { dial = it.frequency } }

    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        viewModel.note.collect { n ->
            note = when (n) {
                is RadioNote.Steering -> context.getString(R.string.radio_steering, n.title)
                RadioNote.Already -> context.getString(R.string.radio_already)
                is RadioNote.Less -> context.getString(R.string.radio_less_done, n.artist)
                RadioNote.Failed -> context.getString(R.string.radio_failed)
            }
        }
    }
    LaunchedEffect(note) {
        if (note != null) {
            delay(3_500)
            note = null
        }
    }

    // The same lambda every time, so the station rows do not redraw when the tuner changes.
    val tune: (Station) -> Unit = remember(viewModel) {
        { s ->
            dial = s.frequency
            viewModel.tune(s)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_radio"),
        contentPadding = PaddingValues(top = LocalTopChromePadding.current, bottom = LocalBottomChromePadding.current + 16.dp),
    ) {
        item(key = "title") { ScreenTitle(title = stringResource(R.string.radio_title), onBack = onBack) }
        item(key = "tuner") {
            Tuner(
                stations = stations,
                dial = dial,
                onAir = onAir,
                live = live,
                tuning = tuning,
                note = note,
                onPick = tune,
                onStop = viewModel::stop,
            )
        }
        val station = onAir
        if (station != null) {
            item(key = "onAir") {
                OnAirCard(
                    station = station,
                    track = track,
                    onMode = viewModel::setMode,
                    onMore = viewModel::moreLikeThis,
                    onLess = viewModel::lessOfThis,
                )
            }
        }
        val rows = lineup
        if (rows != null) {
            stationRow("made", R.string.radio_made_for_you, Icons.Rounded.AutoAwesome, rows.madeForYou, onAir, live, tuning, tune)
            stationRow("moods", R.string.radio_moods, Icons.Rounded.Mood, rows.moods, onAir, live, tuning, tune)
            stationRow("artists", R.string.radio_artists, Icons.Rounded.Mic, rows.artists, onAir, live, tuning, tune)
            stationRow("recent", R.string.radio_recent, Icons.Rounded.History, rows.recent, onAir, live, tuning, tune)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.stationRow(
    key: String,
    title: Int,
    icon: ImageVector,
    stations: List<Station>,
    onAir: Station?,
    live: Boolean,
    tuning: String?,
    onTune: (Station) -> Unit,
) {
    if (stations.isEmpty()) return
    item(key = "${key}Title", contentType = "header") { SectionHeader(stringResource(title), icon = icon) }
    item(key = key, contentType = "stations") {
        LazyRow(
            contentPadding = PaddingValues(horizontal = MelodixTheme.spacing.page),
            horizontalArrangement = Arrangement.spacedBy(MelodixTheme.spacing.m),
        ) {
            items(stations, key = { it.id }) { s ->
                StationTile(s, onAir = s.id == onAir?.id, live = live, tuning = s.id == tuning, onClick = { onTune(s) })
            }
        }
    }
}

/**
 * The big radio display: On air / Off air, the frequency in large figures, the
 * station's name, a play (or stop) button in its colour, and the dial.
 */
@Composable
private fun Tuner(
    stations: List<Station>,
    dial: Float,
    onAir: Station?,
    live: Boolean,
    tuning: String?,
    note: String?,
    onPick: (Station) -> Unit,
    onStop: () -> Unit,
) {
    val spacing = MelodixTheme.spacing
    // While a finger drags the needle: where it is (kept here, so dragging redraws only the tuner).
    var dragging by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(dial) { dragging = null }
    val frequency = dragging ?: dial
    val selected = RadioDial.nearest(stations, frequency)
    val onPlay = { selected?.let(onPick) }
    val color = stationColor(selected?.frequency ?: frequency)
    val playingThis = selected != null && selected.id == onAir?.id
    val tuningThis = selected != null && selected.id == tuning
    Column(
        modifier = Modifier
            .padding(horizontal = spacing.page, vertical = spacing.s)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.verticalGradient(listOf(color.copy(alpha = 0.26f), MelodixTheme.colors.card)))
            .padding(spacing.l)
            .testTag("radio_tuner"),
    ) {
        OnAirPill(on = onAir != null, live = live)
        Row(modifier = Modifier.padding(top = spacing.m), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = RadioDial.label(selected?.frequency ?: frequency),
                        style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-1).sp),
                        modifier = Modifier.testTag("radio_frequency"),
                    )
                    Text(
                        text = stringResource(R.string.radio_fm),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = color,
                        modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
                    )
                }
                Text(
                    text = selected?.name ?: stringResource(R.string.radio_pick),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        tuningThis -> stringResource(R.string.radio_tuning)
                        else -> selected?.about?.takeIf { it.isNotEmpty() } ?: stringResource(R.string.radio_pick)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RoundStationButton(
                color = color,
                onClick = { if (playingThis) onStop() else onPlay() },
                modifier = Modifier.testTag("radio_play"),
            ) {
                when {
                    tuningThis -> CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
                    playingThis -> Icon(Icons.Rounded.Stop, stringResource(R.string.radio_stop), tint = Color.White, modifier = Modifier.size(32.dp))
                    else -> Icon(
                        Icons.Rounded.PlayArrow,
                        stringResource(R.string.radio_play, selected?.name.orEmpty()),
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(spacing.m))
        FmDial(
            stations = stations,
            frequency = frequency,
            onAirId = onAir?.id,
            onPreview = { dragging = it },
            onPick = { dragging = null; onPick(it) },
        )
        AnimatedVisibility(visible = note != null, enter = fadeIn(), exit = fadeOut()) {
            Text(
                text = note.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = spacing.s)
                    .testTag("radio_note"),
            )
        }
    }
}

/**
 * The station on air: the song playing now, and the steering: Familiar, Balanced or
 * Discover, "More like this" and "Not for this station".
 */
@Composable
private fun OnAirCard(
    station: Station,
    track: Track?,
    onMode: (Int) -> Unit,
    onMore: () -> Unit,
    onLess: () -> Unit,
) {
    val spacing = MelodixTheme.spacing
    val color = stationColor(station.frequency)
    Column(
        modifier = Modifier
            .padding(horizontal = spacing.page, vertical = spacing.s)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(MelodixTheme.colors.card)
            .padding(spacing.l)
            .testTag("radio_on_air"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                CoverImage(model = track?.artworkUrl, contentDescription = null, modifier = Modifier.size(56.dp))
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = spacing.m),
            ) {
                Text(
                    text = stringResource(R.string.radio_now, station.name),
                    style = MaterialTheme.typography.labelLarge,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track?.title.orEmpty(),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track?.artistLine.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SegmentedPills(
            options = listOf(
                stringResource(R.string.radio_familiar),
                stringResource(R.string.radio_balanced),
                stringResource(R.string.radio_discover),
            ),
            selectedIndex = station.mode,
            onSelect = onMode,
            modifier = Modifier
                .padding(top = spacing.l)
                .testTag("radio_mode"),
        )
        Row(
            modifier = Modifier
                .padding(top = spacing.m)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.s),
        ) {
            SteerButton(Icons.Rounded.ThumbUp, stringResource(R.string.radio_more_like), onMore, Modifier.weight(1f).testTag("radio_more"))
            SteerButton(Icons.Rounded.ThumbDown, stringResource(R.string.radio_less), onLess, Modifier.weight(1f).testTag("radio_less"))
        }
    }
}

@Composable
private fun SteerButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
    }
}
