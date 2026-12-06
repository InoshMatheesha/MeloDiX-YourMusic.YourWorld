package io.github.inoshmatheesha.melodix.feature.player

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.data.lyrics.LrcParser
import io.github.inoshmatheesha.melodix.core.model.LyricLine
import io.github.inoshmatheesha.melodix.core.model.Lyrics
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlin.math.max
import kotlin.math.min

/** What the lyrics area shows. */
sealed interface LyricsUiState {
    data object Loading : LyricsUiState
    data class Ready(val lyrics: Lyrics) : LyricsUiState
    /** Not saved and the phone is offline (or LRCLIB did not answer). */
    data object Failed : LyricsUiState
}

/**
 * The lyrics under the controls, as in the old app: big centred lines that scroll
 * along with the song. The line being sung fills with white from start to end, the
 * others are dim, and the list fades out at its top and bottom. Tap a line to jump
 * there. Scrolling by hand pauses the follow for a few seconds.
 *
 * @param trackId the song, so a new song starts at the top.
 * @param positionMs where the song is now (read every frame while it plays).
 * @param active whether the area is on screen (not covered by the queue).
 */
@Composable
internal fun LyricsPane(
    trackId: String?,
    state: LyricsUiState,
    positionMs: () -> Long,
    playing: Boolean,
    active: Boolean,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = MelodixTheme.motion
    AnimatedContent(
        targetState = trackId to state,
        contentKey = { (id, s) -> id + ":" + s::class.simpleName },
        transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
        modifier = modifier.testTag("lyrics"),
        label = "lyrics",
    ) { (_, shown) ->
        when (shown) {
            LyricsUiState.Loading -> LoadingLines()
            LyricsUiState.Failed -> Message(
                text = stringResource(R.string.lyrics_failed),
                action = { PillButton(text = stringResource(R.string.lyrics_retry), onClick = onRetry) },
            )
            is LyricsUiState.Ready -> when (val lyrics = shown.lyrics) {
                is Lyrics.Synced -> SyncedLyrics(lyrics.lines, positionMs, playing, active, onSeek)
                is Lyrics.Plain -> PlainLyrics(lyrics.lines)
                Lyrics.Instrumental -> Message(text = stringResource(R.string.lyrics_instrumental), icon = true)
                Lyrics.None -> Message(text = stringResource(R.string.lyrics_none))
            }
        }
    }
}

/** Synced lyrics: the list that follows the song. */
@Composable
private fun SyncedLyrics(
    lines: List<LyricLine>,
    positionMs: () -> Long,
    playing: Boolean,
    active: Boolean,
    onSeek: (Long) -> Unit,
) {
    // The song's position, once per frame while it plays and the lyrics are on screen.
    var position by remember { mutableLongStateOf(positionMs()) }
    LaunchedEffect(playing, active, lines) {
        position = positionMs()
        if (!playing || !active) return@LaunchedEffect
        while (true) {
            // An endless animation: UI tests pause it (so the screen can settle), the app never does.
            withInfiniteAnimationFrameNanos { }
            position = positionMs()
        }
    }
    val activeIndex by remember(lines) { derivedStateOf { LrcParser.activeIndex(lines, position + LEAD_MS) } }

    val listState = rememberLazyListState()
    // When the list was last scrolled by hand (0 = following the song).
    var touchedAt by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            when (it) {
                is DragInteraction.Start -> dragging = true
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    dragging = false
                    touchedAt = SystemClock.uptimeMillis()
                }
            }
        }
    }
    // Follow the song: centre the line being sung. After a hand scroll, wait a moment first.
    val reduced = MelodixTheme.motion.reduced
    var firstScroll by remember(lines) { mutableStateOf(true) }
    LaunchedEffect(activeIndex, touchedAt, dragging) {
        if (dragging) return@LaunchedEffect
        val waited = SystemClock.uptimeMillis() - touchedAt
        if (touchedAt != 0L && waited < RESUME_MS) kotlinx.coroutines.delay(RESUME_MS - waited)
        touchedAt = 0L
        listState.centerOn(activeIndex.coerceAtLeast(0), animate = !firstScroll && !reduced)
        firstScroll = false
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Room above the first line and below the last, so every line can reach the middle.
        val edge = maxHeight * 0.42f
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = edge, bottom = edge),
            modifier = Modifier
                .fillMaxSize()
                .fadingEdges()
                .testTag("lyrics_synced"),
        ) {
            itemsIndexed(lines, key = { i, _ -> i }, contentType = { _, _ -> "line" }) { index, line ->
                val end = lines.getOrNull(index + 1)?.timeMs
                LyricLineText(
                    line = line,
                    isActive = index == activeIndex,
                    progress = { fillProgress(line, end, position + LEAD_MS) },
                    onClick = {
                        onSeek(line.timeMs)
                        position = line.timeMs
                        touchedAt = 0L
                    },
                )
            }
            item(key = "credit", contentType = "credit") { Credit() }
        }
    }
}

/**
 * One line. The line being sung is drawn twice: dim, then bright on top, cut off where
 * the singing is (line by line when it wraps). A line that just ended fades back to dim.
 */
@Composable
private fun LyricLineText(line: LyricLine, isActive: Boolean, progress: () -> Float, onClick: () -> Unit) {
    val glow by animateFloatAsState(if (isActive) 1f else 0f, spring(stiffness = 300f), label = "glow")
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val text = line.text.ifBlank { BREAK }
    Text(
        text = text,
        style = LineStyle,
        color = Color.White.copy(alpha = DIM),
        textAlign = TextAlign.Center,
        onTextLayout = { layout = it },
        modifier = Modifier
            .fillMaxWidth()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 11.dp)
            .drawWithContent {
                drawContent()
                val result = layout ?: return@drawWithContent
                when {
                    // Being sung: bright up to where the singing is.
                    isActive -> clipPath(fillPath(result, progress())) { drawText(result, color = Color.White) }
                    // Just sung: the bright copy fades away.
                    glow > 0.01f -> drawText(result, color = Color.White.copy(alpha = glow * (1f - DIM)))
                }
            },
    )
}

/** Plain lyrics: all lines alike, no times. */
@Composable
private fun PlainLyrics(lines: List<String>) {
    LazyColumn(
        contentPadding = PaddingValues(vertical = 40.dp),
        modifier = Modifier
            .fillMaxSize()
            .fadingEdges()
            .testTag("lyrics_plain"),
    ) {
        item(key = "note", contentType = "note") {
            Text(
                text = stringResource(R.string.lyrics_not_synced),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.4f),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            )
        }
        itemsIndexed(lines, key = { i, _ -> i }, contentType = { _, _ -> "line" }) { _, line ->
            if (line.isBlank()) {
                Spacer(Modifier.height(18.dp))
            } else {
                Text(
                    text = line,
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize * 0.8f),
                    color = Color.White.copy(alpha = 0.72f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 4.dp),
                )
            }
        }
        item(key = "credit", contentType = "credit") { Credit() }
    }
}

/** While the lyrics load: three dim bars where the lines will be. */
@Composable
private fun LoadingLines() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
    ) {
        listOf(0.62f, 0.78f, 0.5f).forEach { fraction ->
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(22.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f)),
            )
        }
    }
}

/** A calm message in the lyrics area (no lyrics, instrumental, offline). */
@Composable
private fun Message(text: String, icon: Boolean = false, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (icon) {
            Icon(
                Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.3f),
                modifier = Modifier.size(36.dp).padding(bottom = 4.dp),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.headlineSmall,
            color = Color.White.copy(alpha = 0.26f),
            textAlign = TextAlign.Center,
        )
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

/** Where the lyrics come from, under the last line. */
@Composable
private fun Credit() {
    Text(
        text = stringResource(R.string.lyrics_credit),
        style = MaterialTheme.typography.labelSmall,
        color = Color.White.copy(alpha = 0.3f),
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
    )
}

/** Fades the list out at its top and bottom edges. */
private fun Modifier.fadingEdges(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                0.16f to Color.Black,
                0.84f to Color.Black,
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

/**
 * Scrolls so item [index] sits in the middle. A spring when it is near, a jump when it
 * is far away (after a seek).
 */
private suspend fun LazyListState.centerOn(index: Int, animate: Boolean) {
    fun delta(): Float? {
        val info = layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
        val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2f
        return item.offset + item.size / 2f - middle
    }
    val near = delta()
    if (near != null) {
        if (animate) animateScrollBy(near, spring(dampingRatio = 1f, stiffness = 90f)) else scrollBy(near)
        return
    }
    scrollToItem(index)
    delta()?.let { scrollBy(it) }
}

/**
 * How far through [line] the singing is, 0..1: from the line's start to the next
 * line's, but no slower than the words need (a long pause after a line should not
 * leave it half lit).
 */
internal fun fillProgress(line: LyricLine, nextStartMs: Long?, positionMs: Long): Float {
    val span = min(
        (nextStartMs ?: (line.timeMs + MAX_FILL_MS)) - line.timeMs,
        max(MIN_FILL_MS, line.text.length * MS_PER_CHAR),
    ).coerceAtLeast(1)
    return ((positionMs - line.timeMs).toFloat() / span).coerceIn(0f, 1f)
}

/**
 * The part of the text that is lit when [progress] of it is sung: whole lines before
 * the singing, part of the line it is in. Works for right-to-left lines too.
 */
private fun fillPath(layout: TextLayoutResult, progress: Float): Path {
    val path = Path()
    val length = layout.layoutInput.text.length
    val sung = progress * length
    for (lineIndex in 0 until layout.lineCount) {
        val start = layout.getLineStart(lineIndex)
        val end = layout.getLineEnd(lineIndex, visibleEnd = true)
        val top = layout.getLineTop(lineIndex)
        val bottom = layout.getLineBottom(lineIndex)
        val left = layout.getLineLeft(lineIndex)
        val right = layout.getLineRight(lineIndex)
        when {
            sung >= end -> path.addRect(Rect(left, top, right, bottom))
            sung > start -> {
                val rtl = layout.getParagraphDirection(start) == ResolvedTextDirection.Rtl
                val at = sung.toInt().coerceIn(start, end - 1)
                val x0 = layout.getHorizontalPosition(at, usePrimaryDirection = true)
                val x1 = if (at + 1 >= end) {
                    if (rtl) left else right
                } else {
                    layout.getHorizontalPosition(at + 1, usePrimaryDirection = true)
                }
                val x = x0 + (x1 - x0) * (sung - at)
                val from = if (rtl) right else left
                path.addRect(Rect(min(from, x), top, max(from, x), bottom))
            }
        }
    }
    return path
}

private val LineStyle
    @Composable get() = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold)

/** How dim the lines that are not being sung are. */
private const val DIM = 0.3f

/** Shown for a music break (a line with no words). */
private const val BREAK = "• • •"

/** Lines light up this much early: the eye reads a moment before the ear hears. */
private const val LEAD_MS = 120L

/** After a hand scroll, the list goes back to the song after this long. */
private const val RESUME_MS = 3_000L

private const val MIN_FILL_MS = 1_200L
private const val MAX_FILL_MS = 6_000L
private const val MS_PER_CHAR = 110L
