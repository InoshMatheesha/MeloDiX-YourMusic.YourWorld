package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.inoshmatheesha.melodix.core.player.Sleep
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The sleep timer's sheet: turning the ring, starting and cancelling, with a fake timer. */
@RunWith(AndroidJUnit4::class)
class SleepSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private var sleep by mutableStateOf<Sleep>(Sleep.Off)
    private var started: Int? = null
    private var dismissed = false

    @Before
    fun show() {
        compose.setContent {
            MelodixTheme {
                Box(Modifier.fillMaxSize()) {
                    SleepSheet(
                        visible = true,
                        sleep = sleep,
                        leftMs = { started?.takeIf { sleep is Sleep.At }?.let { it * 60_000L } },
                        actions = SleepActions(
                            start = {
                                started = it
                                sleep = Sleep.At(it.toLong())
                            },
                            startEndOfSong = { sleep = Sleep.EndOfSong },
                            cancel = { sleep = Sleep.Off },
                        ),
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }
        // The dial looks at the clock for as long as it is shown.
        compose.mainClock.autoAdvance = false
        pass()
    }

    @Test
    fun turnToATimeStartAndCancel() {
        time("45 min")
        turn(45f, 60f, 75f, 90f)
        time("1 h 30 min")
        compose.onNodeWithTag("sleep_start").performClick()
        pass()
        assertEquals(90, started)
        time("1 h 30 min")
        // Turned while it runs: the new time counts at once.
        turn(90f, 70f, 50f, 30f)
        assertEquals(30, started)
        compose.onNodeWithTag("sleep_start").performClick()
        pass()
        assertEquals(Sleep.Off, sleep)
    }

    @Test
    fun theRingStopsAtItsEnds() {
        turn(45f, 80f, 110f, 125f, 140f)
        time("2 h")
        turn(119f, 90f, 60f, 30f, 0f, -20f)
        time("5 min")
        assertFalse(dismissed)
    }

    @Test
    fun theEndOfTheSong() {
        compose.onNodeWithTag("sleep_song").performClick()
        pass()
        time("End of song")
        compose.onNodeWithTag("sleep_start").performClick()
        pass()
        assertEquals(Sleep.EndOfSong, sleep)
        // A time instead.
        turn(20f, 25f)
        time("25 min")
        assertEquals(25, started)
    }

    private fun pass() = compose.mainClock.advanceTimeBy(1_500)

    private fun time(text: String) {
        compose.onNodeWithTag("sleep_time", useUnmergedTree = true).assertTextEquals(text)
    }

    /** A finger on the ring, from one time to the next. */
    private fun turn(vararg minutes: Float) {
        compose.onNodeWithTag("sleep_dial").performTouchInput {
            down(at(minutes.first()))
            minutes.toList().zipWithNext().forEach { (a, b) -> repeat(5) { moveTo(at(a + (b - a) * (it + 1) / 5)) } }
            up()
        }
        pass()
    }

    private fun TouchInjectionScope.at(minutes: Float): Offset {
        val a = 2 * PI.toFloat() * minutes / 120f
        return center + Offset(sin(a), -cos(a)) * (width * 112f / 270f)
    }
}
