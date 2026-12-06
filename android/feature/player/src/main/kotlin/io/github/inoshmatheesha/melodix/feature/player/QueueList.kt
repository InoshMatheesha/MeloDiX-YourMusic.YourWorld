package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.text.format.DateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.zIndex
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.player.QueueState
import io.github.inoshmatheesha.melodix.core.ui.component.CoverImage
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillStyle
import io.github.inoshmatheesha.melodix.core.ui.component.ReorderState
import io.github.inoshmatheesha.melodix.core.ui.component.rememberReorderState
import io.github.inoshmatheesha.melodix.core.ui.component.reorderHandle
import io.github.inoshmatheesha.melodix.core.ui.component.reorderOnLongPress
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Date

/** Keys of the up-next rows start with this; only those rows can be dragged. */
private const val ROW = "row:"

/** Left and right padding inside the queue. */
private val QueueSide = 16.dp

/**
 * The queue, as in the old app: the song playing now on a card, then "Next up" with
 * every song after it, then when the queue ends. Rows can be dragged (by the handle,
 * or anywhere after a long press) to reorder, swiped left to remove, and tapped to play.
 *
 * Used by the queue card in Now Playing and by the Queue page.
 *
 * @param header items shown above the queue (the title and buttons).
 * @param footerInList false when the caller pins [QueueFooter] under the list itself.
 * @param showNowCard false where the playing song is already shown above the list.
 * @param sections when given, the list is split like Now Playing's queue: "Playing next"
 *   (with + and Clear) and "Autoplay: more like this" for the songs autoplay added.
 * @param entrance when set (an uptime in ms), the rows slide up and fade in one after
 *   the other from that moment, 30 ms apart.
 */
@Composable
internal fun QueueList(
    queue: QueueState,
    isPlaying: Boolean,
    onPlayUpNext: (index: Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    onRemove: (index: Int) -> Unit,
    positionMs: () -> Long,
    durationMs: () -> Long,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    listState: LazyListState = rememberLazyListState(),
    footerInList: Boolean = true,
    showNowCard: Boolean = true,
    sections: QueueSections? = null,
    entrance: Long? = null,
    header: LazyListScope.() -> Unit = {},
) {
    val upNext = queue.upNext
    val keyed = remember(upNext) { QueueState.keysOf(upNext).zip(upNext) }

    // While a row is dragged the list shows this local order; the player hears about
    // the move once, when the finger lifts.
    var dragOrder by remember { mutableStateOf<List<Pair<String, Track>>?>(null) }
    var dragBase by remember { mutableStateOf<List<Pair<String, Track>>?>(null) }
    val shown = dragOrder ?: keyed

    val reorder = rememberReorderState(
        listState = listState,
        canReorder = { it is String && it.startsWith(ROW) },
        onSwap = { fromKey, toKey ->
            val order = dragOrder ?: keyed.also { dragBase = it }
            val from = order.indexOfFirst { ROW + it.first == fromKey }
            val to = order.indexOfFirst { ROW + it.first == toKey }
            if (from >= 0 && to >= 0) dragOrder = order.toMutableList().apply { add(to, removeAt(from)) }
        },
        onDrop = { key ->
            val order = dragOrder
            val base = dragBase
            dragOrder = null
            dragBase = null
            // If the queue changed during the drag (the song ended), drop the move: the
            // indexes would point at other songs.
            if (order != null && base != null && base == keyed) {
                val from = base.indexOfFirst { ROW + it.first == key }
                val to = order.indexOfFirst { ROW + it.first == key }
                if (from >= 0 && to >= 0 && from != to) onMove(from, to)
            }
        },
    )

    LazyColumn(
        state = listState,
        modifier = modifier.testTag("queue_list"),
        contentPadding = contentPadding,
    ) {
        header()
        val current = queue.current
        if (current != null && showNowCard) {
            item(key = "now", contentType = "now") {
                NowPlayingCard(current, isPlaying, Modifier.animateItem())
            }
        }
        if (shown.isEmpty()) {
            if (current != null) item(key = "nothing", contentType = "nothing") { NothingNext(Modifier.animateItem()) }
        } else {
            if (sections == null) {
                item(key = "next_label", contentType = "label") {
                    SectionLabel(stringResource(R.string.queue_next_up), Modifier.animateItem())
                }
            } else {
                item(key = "next_label", contentType = "label") {
                    PlayingNextHeader(sections, Modifier.animateItem().staggerIn(0, entrance))
                }
            }
            // Where "Autoplay: more like this" starts (only in the split list).
            val split = if (sections != null) queue.autoplayStart.takeIf { it in shown.indices } ?: shown.size else shown.size
            fun LazyListScope.rows(from: Int, until: Int, orderOffset: Int) {
                val part = shown.subList(from, until)
                itemsIndexed(part, key = { _, row -> ROW + row.first }, contentType = { _, _ -> "row" }) { i, row ->
                    val index = from + i
                    val rowKey = ROW + row.first
                    val dragging = reorder.draggingKey == rowKey
                    QueueRow(
                        track = row.second,
                        index = index,
                        count = shown.size,
                        rowKey = rowKey,
                        reorder = reorder,
                        dragging = dragging,
                        onPlay = onPlayUpNext,
                        onMove = onMove,
                        onRemove = onRemove,
                        modifier = Modifier
                            .zIndex(if (dragging) 1f else 0f)
                            // The dragged row follows the finger, not the list's own animation.
                            .then(if (dragging) Modifier else Modifier.animateItem())
                            .staggerIn(orderOffset + i, entrance)
                            .graphicsLayer { translationY = reorder.offsetOf(rowKey) },
                    )
                }
            }
            rows(0, split, orderOffset = 1)
            if (split < shown.size) {
                item(key = "autoplay_label", contentType = "label") {
                    SectionLabel(
                        stringResource(R.string.queue_autoplay_more),
                        Modifier.animateItem().staggerIn(split + 1, entrance).testTag("queue_autoplay"),
                    )
                }
                rows(split, shown.size, orderOffset = split + 2)
            }
            if (footerInList) item(key = "footer", contentType = "footer") {
                QueueFooter(queue, positionMs, durationMs, Modifier.animateItem())
            }
        }
    }
}

/** What the split queue in Now Playing needs: "+" (find songs to add) and Clear. */
internal class QueueSections(val onAdd: () -> Unit, val onClear: () -> Unit)

/** A small all-caps label above a part of the queue. */
@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.08.em, fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = QueueSide + 4.dp, top = 18.dp, bottom = 6.dp),
    )
}

/** "Playing next", with + (add songs) and Clear on the right. */
@Composable
private fun PlayingNextHeader(sections: QueueSections, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = QueueSide + 4.dp, end = QueueSide - 4.dp, top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.queue_playing_next),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        RoundButton(
            icon = Icons.Rounded.Add,
            contentDescription = stringResource(R.string.queue_add),
            onClick = sections.onAdd,
            size = 36.dp,
            modifier = Modifier.testTag("queue_add"),
        )
        PillButton(
            text = stringResource(R.string.queue_clear),
            onClick = sections.onClear,
            style = PillStyle.Outlined,
            modifier = Modifier.testTag("queue_clear"),
        )
    }
}

/**
 * The row slides up and fades in [order] × 30 ms after [entrance] (an uptime in ms).
 * Rows first shown long after it (scrolled to later) just appear.
 */
@Composable
private fun Modifier.staggerIn(order: Int, entrance: Long?): Modifier {
    if (entrance == null) return this
    val motion = MelodixTheme.motion
    val progress = remember {
        val late = SystemClock.uptimeMillis() - entrance > STAGGER_WINDOW_MS
        Animatable(if (late || motion.reduced) 1f else 0f)
    }
    LaunchedEffect(Unit) {
        if (progress.value >= 1f) return@LaunchedEffect
        val wait = entrance + order.coerceAtMost(MAX_STAGGERED) * STAGGER_MS - SystemClock.uptimeMillis()
        if (wait > 0) delay(wait)
        progress.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = 380f))
    }
    return graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * 28.dp.toPx()
    }
}

private const val STAGGER_MS = 30L
private const val MAX_STAGGERED = 14
private const val STAGGER_WINDOW_MS = 700L

/** "Queue" with "12 songs up next" under it, Clear, and an optional close button. */
@Composable
internal fun QueueHeader(
    upNextCount: Int,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    big: Boolean = false,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = QueueSide + 4.dp, end = QueueSide - 4.dp, top = 4.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.queue_title),
                style = if (big) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall,
            )
            if (upNextCount > 0) {
                Text(
                    text = pluralStringResource(R.plurals.queue_up_next_count, upNextCount, upNextCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (upNextCount > 0) {
            PillButton(
                text = stringResource(R.string.queue_clear),
                onClick = onClear,
                style = PillStyle.Outlined,
                modifier = Modifier.testTag("queue_clear"),
            )
        }
        trailing()
    }
}

/** The song playing now, on a bright glass card, with little bars that dance while it plays. */
@Composable
private fun NowPlayingCard(track: Track, isPlaying: Boolean, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .padding(horizontal = QueueSide)
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
            .padding(10.dp)
            .testTag("queue_now"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CoverImage(model = track.artworkUrl, contentDescription = null, cornerRadius = 10.dp, modifier = Modifier.size(56.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.queue_now_playing).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.1.em, fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                track.artistLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PlayingBars(isPlaying, Modifier.padding(end = 6.dp))
    }
}

/**
 * Four little level bars; they move while music plays and rest when paused (or with
 * reduce motion).
 *
 * They step about 30 times a second, like a real level meter. Each step redraws the
 * screen, and with it the frosted glass on top, so stepping (instead of moving every
 * frame at 120 fps) keeps a playing queue cheap. A paused queue asks for no frames.
 */
@Composable
private fun PlayingBars(playing: Boolean, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurface
    val animate = playing && !MelodixTheme.motion.reduced
    // The time the bars show, in whole steps.
    val shownMs = remember { mutableLongStateOf(0L) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        while (true) {
            // An endless animation: UI tests pause it (so the screen can settle), the app never does.
            val now = withInfiniteAnimationFrameMillis { it }
            val step = now / BAR_STEP_MS * BAR_STEP_MS
            if (step != shownMs.longValue) shownMs.longValue = step
        }
    }
    val resting = listOf(0.45f, 0.7f, 0.55f, 0.85f)
    Row(modifier = modifier.height(18.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
        resting.forEachIndexed { i, rest ->
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .drawBehind {
                        val level = if (animate) barLevel(shownMs.longValue, i) else rest
                        val h = size.height * level
                        drawRoundRect(color, Offset(0f, size.height - h), Size(size.width, h), CornerRadius(size.width / 2))
                    },
            )
        }
    }
}

/** Bar [bar]'s height at [ms]: up and down every 840 ms (0.3 to 1), each bar a little later. */
internal fun barLevel(ms: Long, bar: Int): Float {
    val offset = BAR_OFFSETS_MS[bar % BAR_OFFSETS_MS.size]
    val t = (ms - offset).mod(BAR_PERIOD_MS).toFloat() / BAR_PERIOD_MS
    val upDown = if (t < 0.5f) t * 2f else (1f - t) * 2f
    return 0.3f + 0.7f * FastOutSlowInEasing.transform(upDown)
}

private const val BAR_STEP_MS = 33L
private const val BAR_PERIOD_MS = 840L
private val BAR_OFFSETS_MS = longArrayOf(0, 180, 90, 270)

/**
 * One song up next. Handle on the left (drag at once), cover, title and artist, length.
 * Long press and drag also moves it; swipe left removes it; a tap plays it.
 */
@Composable
private fun QueueRow(
    track: Track,
    index: Int,
    count: Int,
    rowKey: String,
    reorder: ReorderState,
    dragging: Boolean,
    onPlay: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val swipe = remember { Animatable(0f) }
    // The gesture code lives as long as the row; these keep it pointing at today's position.
    val currentIndex by rememberUpdatedState(index)
    val remove by rememberUpdatedState(onRemove)
    val shape = RoundedCornerShape(14.dp)
    val removeColor = colors.error

    val removeLabel = stringResource(R.string.queue_remove)
    val upLabel = stringResource(R.string.queue_move_up)
    val downLabel = stringResource(R.string.queue_move_down)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = QueueSide - 8.dp)
            // The red "remove" area that shows behind the row as it is swiped away.
            .drawBehind {
                val shown = -swipe.value
                if (shown > 0f) {
                    drawRoundRect(
                        color = removeColor.copy(alpha = 0.22f),
                        topLeft = Offset(size.width - shown, 0f),
                        size = Size(shown, size.height),
                        cornerRadius = CornerRadius(14.dp.toPx()),
                    )
                }
            },
    ) {
        Icon(
            imageVector = Icons.Rounded.DeleteOutline,
            contentDescription = null,
            tint = removeColor,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 20.dp)
                .graphicsLayer { alpha = (-swipe.value / 120.dp.toPx()).coerceIn(0f, 1f) },
        )
        Row(
            modifier = Modifier
                .graphicsLayer {
                    translationX = swipe.value
                    if (dragging) {
                        scaleX = 1.02f
                        scaleY = 1.02f
                        shadowElevation = 12.dp.toPx()
                        this.shape = shape
                        clip = true
                    }
                }
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clip(shape)
                .background(if (dragging) colors.surfaceContainerHighest else Color.Transparent)
                .pointerInput(rowKey) {
                    val threshold = size.width * 0.35f
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            scope.launch {
                                if (swipe.value < -threshold) {
                                    swipe.animateTo(-size.width.toFloat())
                                    remove(currentIndex)
                                    swipe.snapTo(0f)
                                } else {
                                    swipe.animateTo(0f)
                                }
                            }
                        },
                        onDragCancel = { scope.launch { swipe.animateTo(0f) } },
                        onHorizontalDrag = { change, amount ->
                            change.consume()
                            scope.launch { swipe.snapTo((swipe.value + amount).coerceAtMost(0f)) }
                        },
                    )
                }
                .reorderOnLongPress(reorder, rowKey)
                .clickable { onPlay(currentIndex) }
                .semantics {
                    customActions = buildList {
                        add(CustomAccessibilityAction(removeLabel) { onRemove(currentIndex); true })
                        if (currentIndex > 0) add(CustomAccessibilityAction(upLabel) { onMove(currentIndex, currentIndex - 1); true })
                        if (currentIndex < count - 1) add(CustomAccessibilityAction(downLabel) { onMove(currentIndex, currentIndex + 1); true })
                    }
                }
                .testTag("queue_row")
                .padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = 56.dp)
                    .reorderHandle(reorder, rowKey)
                    .testTag("queue_handle"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragIndicator,
                    contentDescription = stringResource(R.string.queue_drag),
                    tint = colors.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(20.dp),
                )
            }
            CoverImage(model = track.artworkUrl, contentDescription = null, cornerRadius = 8.dp, modifier = Modifier.size(46.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(track.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    track.artistLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (track.durationMs > 0) {
                Text(formatClock(track.durationMs), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun NothingNext(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.queue_nothing_next_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.queue_nothing_next_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** "Queue ends at 2:54 PM · 2 hr 29 min left", refreshed every 15 seconds. */
@Composable
internal fun QueueFooter(queue: QueueState, positionMs: () -> Long, durationMs: () -> Long, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var remaining by remember { mutableLongStateOf(0L) }
    LaunchedEffect(queue) {
        while (true) {
            remaining = queue.remainingMs(positionMs(), durationMs())
            delay(15_000)
        }
    }
    if (remaining < 1_000) return
    val endsAt = DateFormat.getTimeFormat(context).format(Date(System.currentTimeMillis() + remaining))
    val (hours, minutes) = minutesAndHours(remaining)
    val left = if (hours > 0) {
        stringResource(R.string.queue_hours_minutes, hours.toInt(), minutes.toInt())
    } else {
        stringResource(R.string.queue_minutes, minutes.toInt())
    }
    val full = stringResource(R.string.queue_ends_at, endsAt, left)
    val text = buildAnnotatedString {
        append(full)
        val at = full.indexOf(endsAt)
        if (at >= 0) addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface), at, at + endsAt.length)
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = QueueSide + 4.dp, vertical = 14.dp)
            .testTag("queue_footer"),
    )
}
