package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.compose.runtime.withFrameNanos

/**
 * Drag to reorder for a LazyColumn. The dragged row follows the finger; when its middle
 * passes over another reorderable row the two swap places ([onSwap]), and near the top
 * or bottom edge the list scrolls by itself. [onDrop] gets the dragged row's key when
 * the finger lifts.
 *
 * Rows say they can be dragged by their key ([canReorder]); the others (headers, the
 * now-playing card) stay where they are.
 */
@Stable
class ReorderState(
    private val listState: LazyListState,
    private val scope: CoroutineScope,
    private val edgePx: Float,
    private val canReorder: (key: Any) -> Boolean,
    private val onSwap: (fromKey: Any, toKey: Any) -> Unit,
    private val onDrop: (key: Any) -> Unit,
) {
    /** Key of the row being dragged, or null. */
    var draggingKey by mutableStateOf<Any?>(null)
        private set

    private var dragDelta by mutableFloatStateOf(0f)
    private var startOffset = 0
    private var autoScroll: Job? = null

    // After a swap the list needs one layout pass before the next swap can be judged.
    private var waitingForLayoutAt = -1

    private val draggedItem: LazyListItemInfo?
        get() = draggingKey?.let { key -> listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } }

    /** How far the row with [key] is moved from its place. Read it while drawing. */
    fun offsetOf(key: Any): Float {
        if (key != draggingKey) return 0f
        val item = draggedItem ?: return 0f
        return startOffset + dragDelta - item.offset
    }

    fun start(key: Any) {
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        draggingKey = key
        startOffset = item.offset
        dragDelta = 0f
        waitingForLayoutAt = -1
    }

    fun drag(deltaY: Float) {
        if (draggingKey == null) return
        dragDelta += deltaY
        swapIfOver()
        scrollNearEdges()
    }

    fun end() {
        val key = draggingKey ?: return
        autoScroll?.cancel()
        draggingKey = null
        dragDelta = 0f
        onDrop(key)
    }

    private fun swapIfOver() {
        val dragged = draggedItem ?: return
        if (dragged.index == waitingForLayoutAt) return
        waitingForLayoutAt = -1
        val middle = (startOffset + dragDelta + dragged.size / 2f).toInt()
        val target = listState.layoutInfo.visibleItemsInfo.firstOrNull {
            it.key != dragged.key && canReorder(it.key) && middle in it.offset until it.offset + it.size
        } ?: return
        // Moving the first visible row would make the list follow it; keep the list still.
        val first = listState.firstVisibleItemIndex
        if (target.index == first || dragged.index == first) {
            listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        }
        waitingForLayoutAt = dragged.index
        onSwap(dragged.key, target.key)
    }

    private fun scrollNearEdges() {
        if (autoScroll?.isActive == true) return
        autoScroll = scope.launch {
            while (isActive && draggingKey != null) {
                val speed = edgeSpeed()
                if (speed == 0f) break
                // Scrolling moves the rows under the finger, so the dragged row moves with them.
                val scrolled = listState.scrollBy(speed)
                if (scrolled == 0f) break
                swapIfOver()
                withFrameNanos { }
            }
        }
    }

    /** Pixels per frame to scroll: faster the deeper into the edge zone the row is. */
    private fun edgeSpeed(): Float {
        val dragged = draggedItem ?: return 0f
        val info = listState.layoutInfo
        val top = startOffset + dragDelta
        val bottom = top + dragged.size
        val startEdge = info.viewportStartOffset + info.beforeContentPadding + edgePx
        val endEdge = info.viewportEndOffset - info.afterContentPadding - edgePx
        return when {
            top < startEdge -> -MAX_SCROLL_PX * ((startEdge - top) / edgePx).coerceIn(0f, 1f)
            bottom > endEdge -> MAX_SCROLL_PX * ((bottom - endEdge) / edgePx).coerceIn(0f, 1f)
            else -> 0f
        }
    }

    private companion object {
        const val MAX_SCROLL_PX = 18f
    }
}

@Composable
fun rememberReorderState(
    listState: LazyListState,
    canReorder: (key: Any) -> Boolean,
    onSwap: (fromKey: Any, toKey: Any) -> Unit,
    onDrop: (key: Any) -> Unit,
): ReorderState {
    val scope = rememberCoroutineScope()
    val edgePx = with(LocalDensity.current) { 56.dp.toPx() }
    val swap by rememberUpdatedState(onSwap)
    val drop by rememberUpdatedState(onDrop)
    val reorderable by rememberUpdatedState(canReorder)
    return remember(listState, scope, edgePx) {
        ReorderState(listState, scope, edgePx, { reorderable(it) }, { a, b -> swap(a, b) }, { drop(it) })
    }
}

/** The drag handle: dragging starts at once. */
fun Modifier.reorderHandle(state: ReorderState, key: Any): Modifier = pointerInput(state, key) {
    detectDragGestures(
        onDragStart = { state.start(key) },
        onDragEnd = state::end,
        onDragCancel = state::end,
        onDrag = { change, amount ->
            change.consume()
            state.drag(amount.y)
        },
    )
}

/** The whole row: dragging starts after a long press. */
fun Modifier.reorderOnLongPress(state: ReorderState, key: Any, onStart: () -> Unit = {}): Modifier =
    pointerInput(state, key) {
        detectDragGesturesAfterLongPress(
            onDragStart = {
                onStart()
                state.start(key)
            },
            onDragEnd = state::end,
            onDragCancel = state::end,
            onDrag = { change, amount ->
                change.consume()
                state.drag(amount.y)
            },
        )
    }
