package io.github.inoshmatheesha.melodix.ui

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Drag a page back with a finger from the left edge, on phones that use buttons for
 * navigation (they have no back gesture of their own). With gesture navigation the edge
 * belongs to Android's back gesture, which follows the finger from Android 14: turn this
 * off there, or the two catch the same swipe and cancel each other.
 *
 * The drag is passed on as a back gesture, so the pages move exactly as they do for
 * Android's own (see PageTransitions.kt): the page follows the finger, and letting go
 * past 40% of the way, or with a flick, goes back; otherwise the page slides back.
 * Taps and up-and-down scrolling near the edge still reach the page.
 *
 * @param enabled there is a page to go back to, nothing (a sheet) is open over it, and
 *   the phone has no back gesture of its own.
 */
internal fun Modifier.edgeSwipeBack(enabled: Boolean, dispatcher: OnBackPressedDispatcher?): Modifier =
    if (!enabled || dispatcher == null) this
    else pointerInput(dispatcher) {
        val edge = EdgeWidth.toPx()
        val slop = viewConfiguration.touchSlop
        val flick = FlickSpeed.toPx()
        awaitEachGesture {
            // Watched before the page sees it (Initial pass), so a drag can be claimed.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.x > edge) return@awaitEachGesture
            val width = size.width.toFloat().coerceAtLeast(1f)
            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var dragging = false
            var progress = 0f
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                        .firstOrNull { it.id == down.id } ?: break
                    tracker.addPosition(change.uptimeMillis, change.position)
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (!dragging) {
                        if (!change.pressed) return@awaitEachGesture // a tap: the page's
                        if (abs(dy) > slop && abs(dy) > abs(dx)) return@awaitEachGesture // a scroll
                        if (dx < slop) continue
                        dragging = true
                        dispatcher.dispatchOnBackStarted(backEvent(change.position.x, change.position.y, 0f))
                    }
                    change.consume()
                    progress = (dx / width).coerceIn(0f, 1f)
                    if (!change.pressed) {
                        val speed = tracker.calculateVelocity().x
                        val goBack = speed > flick || (progress > GoBackAt && speed > -flick / 2)
                        if (goBack) dispatcher.onBackPressed() else dispatcher.dispatchOnBackCancelled()
                        dragging = false
                        return@awaitEachGesture
                    }
                    dispatcher.dispatchOnBackProgressed(backEvent(change.position.x, change.position.y, progress))
                }
            } finally {
                // The finger was lost (or the page went away) mid-drag: put the page back.
                if (dragging) dispatcher.dispatchOnBackCancelled()
            }
        }
    }

private fun backEvent(x: Float, y: Float, progress: Float) =
    BackEventCompat(x, y, progress, BackEventCompat.EDGE_LEFT)

/** How close to the left edge a drag must start. */
private val EdgeWidth = 28.dp

/** A flick this fast (per second) to the right goes back however short the drag was. */
private val FlickSpeed = 400.dp

/** Let go past this much of the way and the page goes back. */
private const val GoBackAt = 0.4f
