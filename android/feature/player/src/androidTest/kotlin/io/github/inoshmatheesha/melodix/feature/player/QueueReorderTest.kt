package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.player.QueueState
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The queue's drag to reorder, on a real list with a fake queue (no player, no
 * internet). "Song a" plays; up next: b, c, d, e.
 */
@RunWith(AndroidJUnit4::class)
class QueueReorderTest {

    @get:Rule
    val compose = createComposeRule()

    private val moves = mutableListOf<Pair<Int, Int>>()
    private var queue by mutableStateOf(
        QueueState(listOf("a", "b", "c", "d", "e").map { Track("yt:$it", "Song $it", listOf("Artist"), durationMs = 180_000) }, 0),
    )

    private fun showQueue() {
        compose.setContent {
            MelodixTheme {
                QueueList(
                    queue = queue,
                    isPlaying = true,
                    onPlayUpNext = {},
                    onMove = { from, to ->
                        moves += from to to
                        queue = queue.movedUpNext(from, to)
                    },
                    onRemove = { queue = queue.removedUpNext(it) },
                    positionMs = { 0 },
                    durationMs = { 180_000 },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    private fun rowHeightPx(): Float =
        compose.onAllNodesWithTag("queue_row")[0].fetchSemanticsNode().size.height.toFloat()

    private fun topOf(title: String): Dp = compose.onNodeWithText(title).getBoundsInRoot().top

    /** The up-next titles in the order they are drawn, top to bottom. */
    private fun shownOrder(): List<String> =
        listOf("Song b", "Song c", "Song d", "Song e")
            .filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
            .sortedBy { topOf(it).value }

    /** Drags in small steps, like a finger, so the list can follow. */
    private fun dragBy(totalY: Float, steps: Int = 30): androidx.compose.ui.test.TouchInjectionScope.() -> Unit = {
        repeat(steps) { moveBy(Offset(0f, totalY / steps)) }
    }

    @Test
    fun draggingTheHandleDownMovesTheSong() {
        showQueue()
        val row = rowHeightPx()
        compose.onAllNodesWithTag("queue_handle", useUnmergedTree = true)[0].performTouchInput {
            down(center)
            dragBy(row * 2.1f)()
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(0 to 2), moves)
        assertEquals(listOf("Song c", "Song d", "Song b", "Song e"), shownOrder())
        assertEquals(listOf("yt:a", "yt:c", "yt:d", "yt:b", "yt:e"), queue.tracks.map { it.id })
    }

    @Test
    fun draggingTheHandleUpMovesTheSongToTheTop() {
        showQueue()
        val row = rowHeightPx()
        compose.onAllNodesWithTag("queue_handle", useUnmergedTree = true)[3].performTouchInput {
            down(center)
            dragBy(-row * 3.2f)()
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(3 to 0), moves)
        assertEquals(listOf("Song e", "Song b", "Song c", "Song d"), shownOrder())
    }

    @Test
    fun longPressAnywhereOnTheRowThenDragAlsoMoves() {
        showQueue()
        val row = rowHeightPx()
        compose.onAllNodesWithTag("queue_row")[0].performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            dragBy(row * 1.2f)()
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(0 to 1), moves)
        assertEquals(listOf("Song c", "Song b", "Song d", "Song e"), shownOrder())
    }

    @Test
    fun aDragThatGoesNowhereChangesNothing() {
        showQueue()
        compose.onAllNodesWithTag("queue_handle", useUnmergedTree = true)[1].performTouchInput {
            down(center)
            dragBy(rowHeightPx() * 0.3f)()
            up()
        }
        compose.waitForIdle()
        assertTrue(moves.isEmpty())
        assertEquals(listOf("Song b", "Song c", "Song d", "Song e"), shownOrder())
    }

    @Test
    fun swipingLeftRemovesTheSong() {
        showQueue()
        compose.onAllNodesWithTag("queue_row")[1].performTouchInput { swipeLeft(durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(listOf("yt:a", "yt:b", "yt:d", "yt:e"), queue.tracks.map { it.id })
        compose.onNodeWithText("Song c").assertDoesNotExist()
    }
}
