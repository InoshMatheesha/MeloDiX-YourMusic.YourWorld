package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import android.os.SystemClock
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import io.github.inoshmatheesha.melodix.core.ui.component.fadingMarquee
import kotlin.math.roundToInt
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.player.PlayerState
import io.github.inoshmatheesha.melodix.core.player.QueueState
import io.github.inoshmatheesha.melodix.core.player.BassMeter
import io.github.inoshmatheesha.melodix.core.ui.component.CoverImage
import io.github.inoshmatheesha.melodix.core.ui.component.LocalTrackMenu
import io.github.inoshmatheesha.melodix.core.ui.component.TrackMenuFrom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.rounded.MoreHoriz
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixPalette
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The page behind the glow. */
private val PlayerBase = Color(0xFF0B0B0D)

/**
 * Now Playing, the full-screen player. It slides up over everything (the tab bar too)
 * when [open], and closes with its chevron, a swipe down or Back (with the predictive
 * back peek). Nothing of it is composed while it is closed.
 */
@Composable
fun NowPlayingLayer(
    open: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onAddSongs: () -> Unit = {},
    viewModel: PlayerViewModel = hiltViewModel(),
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val heightPx = constraints.maxHeight.toFloat()
        // 0 = fully open, heightPx = out of sight below the screen.
        val offset = remember { Animatable(heightPx) }
        val motion = MelodixTheme.motion
        val scope = rememberCoroutineScope()
        LaunchedEffect(open, heightPx) {
            offset.animateTo(if (open) 0f else heightPx, motion.gentle())
        }
        val visible by remember { derivedStateOf { offset.value < heightPx - 1f } }
        // Coming from Search: put the keyboard (and its floating toolbar) away.
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(open) {
            if (open) {
                focusManager.clearFocus(force = true)
                keyboard?.hide()
            }
        }
        if (!open && !visible) return@BoxWithConstraints

        // Back: the player follows the gesture down a little, then closes (or springs back).
        PredictiveBackHandler(enabled = open) { events ->
            try {
                events.collect { offset.snapTo(it.progress * heightPx * 0.12f) }
                onClose()
            } catch (e: CancellationException) {
                scope.launch { offset.animateTo(0f, motion.spatial()) }
                throw e
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { translationY = offset.value }
                .testTag("now_playing"),
        ) {
            NowPlayingRoute(
                viewModel = viewModel,
                onClose = onClose,
                onAddSongs = onAddSongs,
                // Swipe down anywhere (not on the queue card) to close.
                dragToClose = Modifier.pointerInput(heightPx) {
                    val tracker = VelocityTracker()
                    detectVerticalDragGestures(
                        onDragStart = { tracker.resetTracking() },
                        onVerticalDrag = { change, amount ->
                            tracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            scope.launch { offset.snapTo((offset.value + amount).coerceAtLeast(0f)) }
                        },
                        onDragEnd = {
                            val speed = tracker.calculateVelocity().y
                            if (offset.value > heightPx * 0.22f || speed > 1_800f) {
                                onClose()
                            } else {
                                scope.launch { offset.animateTo(0f, motion.spatial()) }
                            }
                        },
                        onDragCancel = { scope.launch { offset.animateTo(0f, motion.spatial()) } },
                    )
                },
            )
        }
    }
}

@Composable
private fun NowPlayingRoute(viewModel: PlayerViewModel, onClose: () -> Unit, onAddSongs: () -> Unit, dragToClose: Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val autoplay by viewModel.autoplay.collectAsStateWithLifecycle()
    val liked by viewModel.liked.collectAsStateWithLifecycle()
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val menu = LocalTrackMenu.current
    val sound by viewModel.sound.collectAsStateWithLifecycle()
    var soundOpen by rememberSaveable { mutableStateOf(false) }
    val sleep by viewModel.sleep.collectAsStateWithLifecycle()
    var sleepOpen by rememberSaveable { mutableStateOf(false) }
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = queueOpen) { queueOpen = false }

    // Where we are in the song, four times a second while it plays.
    var position by remember { mutableLongStateOf(viewModel.positionMs()) }
    var duration by remember { mutableLongStateOf(viewModel.durationMs()) }
    val playing = state.isPlaying
    LaunchedEffect(playing, state.track?.id) {
        do {
            position = viewModel.positionMs()
            duration = viewModel.durationMs()
            delay(250)
        } while (playing)
    }

    NowPlayingScreen(
        state = state,
        queue = queue,
        positionMs = position,
        durationMs = duration,
        queueOpen = queueOpen,
        onQueueOpen = { queueOpen = it },
        onClose = onClose,
        onPlayPause = viewModel::togglePlay,
        onPrevious = viewModel::previous,
        onNext = viewModel::next,
        onSeek = { fraction ->
            val target = (fraction * duration).toLong()
            viewModel.seekTo(target)
            position = target
        },
        onPlayUpNext = viewModel::playUpNext,
        onMove = viewModel::moveUpNext,
        onRemove = viewModel::removeUpNext,
        onClear = viewModel::clearUpNext,
        autoplay = autoplay,
        onShuffle = viewModel::toggleShuffle,
        onRepeat = viewModel::cycleRepeat,
        onAutoplay = { viewModel.setAutoplay(!autoplay) },
        onAddSongs = onAddSongs,
        livePositionMs = viewModel::positionMs,
        liveDurationMs = viewModel::durationMs,
        dragToClose = dragToClose,
        liked = liked,
        onLike = viewModel::toggleLike,
        onMore = { state.track?.let { menu.open(it, TrackMenuFrom.Player) } },
        bassMeter = viewModel.bassMeter,
        lyrics = lyrics,
        onLyricsSeek = { target ->
            viewModel.seekTo(target)
            position = target
        },
        onLyricsRetry = viewModel::retryLyrics,
        showLyrics = settings.showLyrics,
        onShowLyrics = viewModel::setShowLyrics,
        pulseStrength = if (settings.bassPulse) settings.pulseStrength else 0f,
        soundOn = sound.active,
        onSound = { soundOpen = true },
        sleepLabel = sleepLabel(sleep, viewModel::sleepLeftMs),
        onSleep = { sleepOpen = true },
    )

    Box(Modifier.fillMaxSize()) {
        val comparing by viewModel.comparingSound.collectAsStateWithLifecycle()
        SoundSheet(
            visible = soundOpen,
            choice = sound,
            comparing = comparing,
            actions = viewModel.soundActions,
            onDismiss = { soundOpen = false },
        )
        SleepSheet(
            visible = sleepOpen,
            sleep = sleep,
            leftMs = viewModel::sleepLeftMs,
            actions = viewModel.sleepActions,
            onDismiss = { sleepOpen = false },
        )
    }
}

/**
 * The old app's player, top to bottom: round cover, title and artist, previous / play /
 * next, the progress line, volume and Queue, then the lyrics.
 * The page sits on a soft gradient of the cover's colours. The cover pulses with the
 * bass ([pulseStrength], 0 = still).
 *
 * The lyrics button (top right) hides the lyrics: the cover then grows big and the
 * player sits in the middle of the page, in one spring.
 *
 * Queue turns the page into the queue in one spring (a hero move): the cover shrinks
 * into a rounded thumbnail at the top left, the title and artist slide next to it and
 * get smaller, the shuffle / repeat / autoplay pills fade in, the controls move up
 * under them, and the queue rows slide up into the lyrics area one after the other.
 * Queue again (or Back) plays it all in reverse.
 */
@Composable
internal fun NowPlayingScreen(
    state: PlayerState,
    queue: QueueState,
    positionMs: Long,
    durationMs: Long,
    queueOpen: Boolean,
    onQueueOpen: (Boolean) -> Unit,
    onClose: () -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Float) -> Unit,
    onPlayUpNext: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit,
    onClear: () -> Unit,
    livePositionMs: () -> Long,
    liveDurationMs: () -> Long,
    dragToClose: Modifier = Modifier,
    autoplay: Boolean = true,
    onShuffle: () -> Unit = {},
    onRepeat: () -> Unit = {},
    onAutoplay: () -> Unit = {},
    onAddSongs: () -> Unit = {},
    liked: Boolean = false,
    onLike: () -> Unit = {},
    onMore: () -> Unit = {},
    bassMeter: BassMeter? = null,
    lyrics: Pair<String?, LyricsUiState> = null to LyricsUiState.Ready(io.github.inoshmatheesha.melodix.core.model.Lyrics.None),
    onLyricsSeek: (Long) -> Unit = {},
    onLyricsRetry: () -> Unit = {},
    showLyrics: Boolean = true,
    onShowLyrics: (Boolean) -> Unit = {},
    pulseStrength: Float = 0.6f,
    soundOn: Boolean = false,
    onSound: () -> Unit = {},
    sleepLabel: String? = null,
    onSleep: () -> Unit = {},
) {
    val track = state.track
    val motion = MelodixTheme.motion

    // The background: the cover's two colours, blending over when the song changes.
    val palette = rememberCoverColors(track?.artworkUrl)
    val main by animateColorAsState(palette?.main ?: MelodixPalette.PrimaryContainer, motion.gentle(), label = "main")
    val second by animateColorAsState(palette?.second ?: MelodixPalette.PrimaryContainer, motion.gentle(), label = "second")

    // 0 = the player, 1 = the queue. Read only while placing and drawing.
    val morph = remember { Animatable(if (queueOpen) 1f else 0f) }
    LaunchedEffect(queueOpen) {
        morph.animateTo(if (queueOpen) 1f else 0f, if (motion.reduced) snap() else HeroSpring)
    }
    // When the queue opened (for the rows coming in one after the other).
    var entrance by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(queueOpen) { if (queueOpen) entrance = SystemClock.uptimeMillis() }
    // The queue list exists only while it is (partly) on screen.
    val queueShown by remember { derivedStateOf { morph.value > 0.001f } }
    val t = { morph.value }

    // 1 = lyrics under the controls, 0 = no lyrics and a big cover. Read only while placing.
    val lyricsShown = remember { Animatable(if (showLyrics) 1f else 0f) }
    LaunchedEffect(showLyrics) {
        lyricsShown.animateTo(if (showLyrics) 1f else 0f, if (motion.reduced) snap() else HeroSpring)
    }
    val lyricsComposed by remember { derivedStateOf { lyricsShown.value > 0.001f } }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(PlayerBase)
            .coverGradient({ main }, { second })
            .then(dragToClose),
    ) {
        // Sideways (landscape): the player on the left, the lyrics or the queue on the
        // right, and the cover stays big and round (no hero move into a thumbnail).
        val landscape = maxWidth > maxHeight
        val hero: () -> Float = if (landscape) NoHero else t
        // The bass pulse of the big round cover (still in the queue, where the cover is small).
        val pulse = bassMeter?.takeIf { pulseStrength > 0f }?.let {
            rememberBassPulse(it, playing = state.isPlaying, active = !queueOpen || landscape)
        }
        val coverSize = (maxWidth * 0.40f).coerceIn(140.dp, 210.dp)
        // Without lyrics the cover takes most of the width (less on short screens).
        val bigCoverSize = (maxWidth * 0.80f).coerceAtMost(380.dp)
        Layout(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                // Sideways, keep clear of the camera cutout.
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
            content = {
                Row(
                    modifier = Modifier.layoutId(Part.Top).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundButton(
                        icon = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.now_playing_close),
                        onClick = onClose,
                        size = 40.dp,
                        modifier = Modifier.testTag("now_playing_close"),
                    )
                    Spacer(Modifier.weight(1f))
                    // Sleep timer, sound presets and lyrics on / off (only on the player; the queue has its own header).
                    AnimatedVisibility(visible = !queueOpen, enter = fadeIn(), exit = fadeOut()) {
                        SleepButton(
                            label = sleepLabel,
                            onClick = onSleep,
                            modifier = Modifier.padding(end = 10.dp).testTag("now_playing_sleep"),
                        )
                    }
                    AnimatedVisibility(visible = !queueOpen, enter = fadeIn(), exit = fadeOut()) {
                        RoundButton(
                            icon = Icons.Rounded.GraphicEq,
                            contentDescription = stringResource(R.string.sound_title),
                            onClick = onSound,
                            size = 40.dp,
                            selected = soundOn,
                            modifier = Modifier.padding(end = 10.dp).testTag("now_playing_sound"),
                        )
                    }
                    AnimatedVisibility(visible = !queueOpen, enter = fadeIn(), exit = fadeOut()) {
                        RoundButton(
                            icon = Icons.Rounded.Lyrics,
                            contentDescription = stringResource(
                                if (showLyrics) R.string.now_playing_hide_lyrics else R.string.now_playing_show_lyrics,
                            ),
                            onClick = { onShowLyrics(!showLyrics) },
                            size = 40.dp,
                            selected = showLyrics,
                            modifier = Modifier.testTag("now_playing_lyrics_toggle"),
                        )
                    }
                }
                // The cover: round and big, or a rounded thumbnail in the queue.
                CoverImage(
                    model = track?.artworkUrl,
                    contentDescription = null,
                    cornerRadius = 0.dp,
                    modifier = Modifier
                        .layoutId(Part.Cover)
                        .graphicsLayer {
                            val p = hero().coerceIn(0f, 1f)
                            shape = RoundedCornerShape(lerp(size.minDimension / 2f, ThumbCorner.toPx(), p))
                            clip = true
                            // Pulses with the bass (only as the big round cover).
                            val swell = 1f + ((pulse?.scale(pulseStrength) ?: 1f) - 1f) * (1f - p)
                            scaleX = swell
                            scaleY = swell
                        }
                        .testTag("now_playing_cover"),
                )
                Column(
                    modifier = Modifier
                        .layoutId(Part.Title)
                        .graphicsLayer {
                            val scale = lerp(1f, TitleScaleInQueue, hero())
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0f, 0f)
                        },
                    // Centred under the cover, left-aligned beside the thumbnail.
                    horizontalAlignment = MorphAlignment(hero),
                ) {
                    Text(
                        text = track?.title.orEmpty(),
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1,
                        modifier = Modifier
                            .fadingMarquee(moving = state.isPlaying)
                            .testTag("now_playing_title"),
                    )
                    Text(
                        text = track?.artistLine.orEmpty(),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .fadingMarquee(moving = state.isPlaying),
                    )
                }
                // Beside the title in the queue: the heart and the song menu.
                Row(
                    modifier = Modifier
                        .layoutId(Part.HeaderActions)
                        .graphicsLayer { alpha = ((t() - 0.4f) / 0.6f).coerceIn(0f, 1f) },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HeartButton(liked = liked, onClick = onLike, tag = "queue_like", size = 40.dp)
                    RoundButton(
                        icon = Icons.Rounded.MoreHoriz,
                        contentDescription = stringResource(R.string.now_playing_more),
                        onClick = onMore,
                        size = 40.dp,
                        modifier = Modifier.testTag("queue_more"),
                    )
                }
                QueueModePills(
                    shuffle = state.shuffle,
                    repeat = state.repeat,
                    autoplay = autoplay,
                    onShuffle = onShuffle,
                    onRepeat = onRepeat,
                    onAutoplay = onAutoplay,
                    modifier = Modifier
                        .layoutId(Part.Pills)
                        .padding(horizontal = 16.dp)
                        .graphicsLayer {
                            val p = t().coerceIn(0f, 1f)
                            alpha = p
                            translationY = (1f - p) * 16.dp.toPx()
                        },
                )
                Column(modifier = Modifier.layoutId(Part.Controls).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (state.failed) {
                        Text(
                            text = stringResource(R.string.now_playing_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(start = 32.dp, end = 32.dp, bottom = 8.dp),
                        )
                    }
                    PlaybackButtons(
                        isPlaying = state.isPlaying,
                        isLoading = state.isLoading,
                        onPrevious = onPrevious,
                        onPlayPause = onPlayPause,
                        onNext = onNext,
                    )
                    Spacer(Modifier.height(18.dp))
                    SeekBar(
                        progress = { if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f },
                        positionMs = positionMs,
                        durationMs = durationMs,
                        onSeek = onSeek,
                        modifier = Modifier.width(272.dp),
                    )
                    Spacer(Modifier.height(14.dp))
                    PlayerActions(
                        onQueue = { onQueueOpen(!queueOpen) },
                        queueActive = queueOpen,
                        liked = liked,
                        onLike = onLike,
                        onMore = onMore,
                    )
                }
                Box(modifier = Modifier.layoutId(Part.Lower)) {
                    // The lyrics area (the queue slides in over it). Gone when lyrics are off.
                    if (showLyrics || lyricsComposed) {
                        LyricsPane(
                            trackId = lyrics.first,
                            state = lyrics.second,
                            positionMs = livePositionMs,
                            playing = state.isPlaying,
                            active = !queueOpen && showLyrics,
                            onSeek = onLyricsSeek,
                            onRetry = onLyricsRetry,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = (1f - t() * 2f).coerceIn(0f, 1f) * lyricsShown.value.coerceIn(0f, 1f)
                                },
                        )
                    }
                    if (queueShown) {
                        QueueList(
                            queue = queue,
                            isPlaying = state.isPlaying,
                            onPlayUpNext = onPlayUpNext,
                            onMove = onMove,
                            onRemove = onRemove,
                            positionMs = livePositionMs,
                            durationMs = liveDurationMs,
                            showNowCard = false,
                            sections = remember(onAddSongs, onClear) { QueueSections(onAdd = onAddSongs, onClear = onClear) },
                            entrance = entrance,
                            contentPadding = PaddingValues(bottom = 16.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                // Going back, the whole list fades out at once.
                                .graphicsLayer { alpha = (t() * 1.6f).coerceIn(0f, 1f) }
                                .testTag("queue_sheet"),
                        )
                    }
                }
            },
        ) { measurables, constraints ->
            val p = morph.value
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            fun part(id: Part) = measurables.first { it.layoutId == id }
            val loose = constraints.copy(minWidth = 0, minHeight = 0)

            val top = part(Part.Top).measure(loose)

            if (landscape) {
                // 0 = no lyrics and no queue: the big cover fills the left half, the title
                // and controls the right half. 1 = the lyrics (or the queue) take the right
                // side, and the cover and controls move closer together on the left.
                val s = maxOf(lyricsShown.value, p).coerceIn(0f, 1f)
                val pad = 16.dp.roundToPx()
                val half = width / 2f
                val paneWidth = (width * SidePane).roundToInt()
                val playerWidth = width - paneWidth
                val columnSplit = minOf(ControlsColumn.roundToPx(), (playerWidth * 0.62f).roundToInt())
                val columnWidth = lerp(half, columnSplit.toFloat(), s).roundToInt()
                val columnX = lerp(half, (playerWidth - columnSplit).toFloat(), s).roundToInt()

                // The cover: as big as fits left of the controls.
                val coverPx = minOf(height - pad * 2, columnX - pad * 2, MaxLandscapeCover.roundToPx()).coerceAtLeast(1)
                val cover = part(Part.Cover).measure(Constraints.fixed(coverPx, coverPx))

                // Title and controls, one block centred in their column.
                val title = part(Part.Title).measure(Constraints(maxWidth = (columnWidth - pad * 2).coerceAtLeast(1)))
                val controls = part(Part.Controls).measure(Constraints(maxWidth = columnWidth))
                val titleGap = 16.dp.roundToPx()
                val blockTop = ((height - title.height - titleGap - controls.height) / 2).coerceAtLeast(0)

                // The lyrics or the queue: the right side, below the top buttons; the
                // queue's shuffle / repeat / autoplay pills sit level with those buttons.
                val pills = part(Part.Pills).measure(Constraints(maxWidth = paneWidth))
                val lowerY = top.height + 4.dp.roundToPx()
                val lower = part(Part.Lower).measure(Constraints.fixed(paneWidth, (height - lowerY).coerceAtLeast(0)))
                val paneX = (playerWidth + (1f - s) * paneWidth * 0.25f).roundToInt()

                return@Layout layout(width, height) {
                    lower.place(paneX, lowerY)
                    pills.place(playerWidth, (top.height - pills.height) / 2)
                    top.place(0, 0)
                    cover.place((columnX - coverPx) / 2, (height - coverPx) / 2)
                    title.place(columnX + (columnWidth - title.width) / 2, blockTop)
                    controls.place(columnX + (columnWidth - controls.width) / 2, blockTop + title.height + titleGap)
                }
            }

            // The heart and menu at the right of the queue's header.
            val headerActions = part(Part.HeaderActions).measure(loose)

            // Title block: centred under the cover → beside the thumbnail, smaller.
            val side = 16.dp.roundToPx()
            val thumb = ThumbSize.roundToPx()
            val titleLeftQueue = side + thumb + 12.dp.roundToPx()
            val maxTitlePlayer = width - 64.dp.roundToPx()
            val titleRoomQueue = width - titleLeftQueue - side - headerActions.width - 8.dp.roundToPx()
            val maxTitleQueue = (titleRoomQueue / TitleScaleInQueue).roundToInt()
            val maxTitle = lerp(maxTitlePlayer.toFloat(), maxTitleQueue.toFloat(), p).roundToInt().coerceAtLeast(1)
            val title = part(Part.Title).measure(Constraints(maxWidth = maxTitle))
            val pills = part(Part.Pills).measure(loose)
            val controls = part(Part.Controls).measure(loose)

            // The big cover: smaller with lyrics under the controls, big (and the whole
            // player centred on the page) without them.
            val l = lyricsShown.value
            val titleGap = 20.dp.roundToPx()
            val belowCover = titleGap + title.height + titleGap + controls.height
            val roomTop = top.height
            val room = height - roomTop
            val withLyrics = coverSize.roundToPx()
            val withoutLyrics = minOf(bigCoverSize.roundToPx(), room - belowCover - 56.dp.roundToPx()).coerceAtLeast(withLyrics)
            val bigCover = lerp(withoutLyrics.toFloat(), withLyrics.toFloat(), l)
            // Centred a little above the middle, which looks centred to the eye.
            val centredTop = roomTop + ((room - withoutLyrics - belowCover) * 0.42f).coerceAtLeast(8.dp.toPx())
            val coverTopPlayer = lerp(centredTop, (roomTop + 8.dp.roundToPx()).toFloat(), l)

            // Cover: big and centred → small at the top left (the queue).
            val coverPx = lerp(bigCover, thumb.toFloat(), p).roundToInt().coerceAtLeast(1)
            val cover = part(Part.Cover).measure(Constraints.fixed(coverPx, coverPx))
            val headerTop = top.height + 4.dp.roundToPx()
            val coverX = lerp((width - bigCover) / 2f, side.toFloat(), p)
            val coverY = lerp(coverTopPlayer, headerTop.toFloat(), p)

            val titleYPlayer = coverTopPlayer + bigCover + titleGap
            val titleYQueue = headerTop + (thumb - title.height * TitleScaleInQueue) / 2f
            val titleX = lerp((width - title.width) / 2f, titleLeftQueue.toFloat(), p)
            val titleY = lerp(titleYPlayer, titleYQueue, p)

            // Pills under the header (they only fade and rise a little).
            val pillsY = headerTop + thumb + 14.dp.roundToPx()

            // Controls: under the title → under the pills.
            val controlsYPlayer = titleYPlayer + title.height + titleGap
            val controlsYQueue = pillsY + pills.height + 18.dp.roundToPx()
            val controlsY = lerp(controlsYPlayer, controlsYQueue.toFloat(), p).roundToInt()

            // Lyrics / queue: everything below the controls.
            val lowerY = controlsY + controls.height + 8.dp.roundToPx()
            val lower = part(Part.Lower).measure(Constraints.fixed(width, (height - lowerY).coerceAtLeast(0)))

            layout(width, height) {
                top.place(0, 0)
                lower.place(0, lowerY)
                controls.place((width - controls.width) / 2, controlsY)
                pills.place(0, pillsY)
                title.place(titleX.roundToInt(), titleY.roundToInt())
                // Only there (and tappable) once the queue is mostly open.
                if (p > 0.4f) {
                    headerActions.place(width - side - headerActions.width, headerTop + (thumb - headerActions.height) / 2)
                }
                cover.place(coverX.roundToInt(), coverY.roundToInt())
            }
        }
    }
}

/** The parts of Now Playing that move between the player and the queue. */
private enum class Part { Top, Cover, Title, HeaderActions, Pills, Controls, Lower }

/** The hero move: about 450 ms, a touch of bounce. */
private val HeroSpring = spring<Float>(dampingRatio = 0.86f, stiffness = 300f)

private val ThumbSize = 56.dp

/** Landscape: no hero move, the cover stays big and round. */
private val NoHero: () -> Float = { 0f }

/** Landscape: how much of the width the lyrics (or the queue) take. */
private const val SidePane = 0.42f

/** Landscape: the title and controls column beside the lyrics. */
private val ControlsColumn = 320.dp

/** Landscape: the biggest the cover gets. */
private val MaxLandscapeCover = 360.dp
private val ThumbCorner = 12.dp
private const val TitleScaleInQueue = 0.78f

private fun lerp(start: Float, stop: Float, fraction: Float) = start + (stop - start) * fraction

/** Lines centred at 0, left-aligned at 1, and everything in between while moving. */
private class MorphAlignment(private val fraction: () -> Float) : Alignment.Horizontal {
    override fun align(size: Int, space: Int, layoutDirection: LayoutDirection): Int {
        val centred = (space - size) / 2f
        val start = if (layoutDirection == LayoutDirection.Ltr) 0f else (space - size).toFloat()
        return lerp(centred, start, fraction().coerceIn(0f, 1f)).roundToInt()
    }
}

/**
 * The soft background: the cover's main colour glowing from the top, its second
 * colour from lower down, both very blurred. The colours are read while drawing,
 * so their fade only redraws.
 */
private fun Modifier.coverGradient(main: () -> Color, second: () -> Color): Modifier = drawBehind {
    val a = main()
    val b = second()
    drawRect(
        Brush.radialGradient(
            colors = listOf(a.copy(alpha = 0.58f), a.copy(alpha = 0.20f), Color.Transparent),
            center = Offset(size.width * 0.3f, size.height * 0.16f),
            radius = size.width * 1.05f,
        ),
    )
    drawRect(
        Brush.radialGradient(
            colors = listOf(b.copy(alpha = 0.42f), b.copy(alpha = 0.12f), Color.Transparent),
            center = Offset(size.width * 0.8f, size.height * 0.55f),
            radius = size.width * 1.1f,
        ),
    )
    drawRect(
        Brush.radialGradient(
            colors = listOf(a.copy(alpha = 0.24f), Color.Transparent),
            center = Offset(size.width * 0.35f, size.height * 0.92f),
            radius = size.width * 0.9f,
        ),
    )
}
