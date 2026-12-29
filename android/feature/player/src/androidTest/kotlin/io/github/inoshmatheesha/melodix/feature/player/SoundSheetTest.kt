package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.inoshmatheesha.melodix.core.player.SoundChoice
import io.github.inoshmatheesha.melodix.core.player.SoundPreset
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Sound sheet: picking, tuning, comparing and going back, with a fake player. */
@RunWith(AndroidJUnit4::class)
class SoundSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private var choice by mutableStateOf(SoundChoice())
    private val compared = mutableListOf<Boolean>()

    @Before
    fun show() {
        compose.setContent {
            MelodixTheme {
                Box(Modifier.fillMaxSize()) {
                    SoundSheet(
                        visible = true,
                        choice = choice,
                        comparing = false,
                        actions = SoundActions(
                            pick = { choice = choice.copy(preset = it, strength = 1f, original = false) },
                            pickOwn = { choice = choice.copy(preset = null, original = false) },
                            strength = { choice = choice.copy(strength = it) },
                            tune = { change -> choice = SoundChoice(own = change(choice.mix)) },
                            reset = { choice = choice.copy(preset = null, original = true) },
                            compare = { compared += it },
                        ),
                        onDismiss = {},
                    )
                }
            }
        }
    }

    @Test
    fun theRecordInTheMiddlePlays() {
        compose.onNodeWithTag("sound_name").assertTextEquals("Original")
        compose.onNodeWithTag("sound_Slowed").performClick()
        compose.onNodeWithTag("sound_Slowed").assertIsSelected()
        compose.onNodeWithTag("sound_name").assertTextEquals("Slowed")
        compose.onNodeWithTag("sound_SlowedReverb").assertIsNotSelected()
        compose.onNodeWithTag("sound_Original").performClick()
        compose.runOnIdle { assertFalse(choice.active) }
    }

    @Test
    fun swipingGoesThroughTheRecords() {
        compose.onNodeWithTag("sound_records").performTouchInput { swipeLeft() }
        compose.runOnIdle { assertTrue("Still ${choice.preset}", choice.preset != null) }
        repeat(6) { compose.onNodeWithTag("sound_records").performTouchInput { swipeLeft() } }
        compose.runOnIdle { assertEquals(SoundPreset.entries.last(), choice.preset) }
        compose.onNodeWithTag("sound_name").assertTextEquals("Workout")
    }

    @Test
    fun theStrength() {
        compose.onNodeWithTag("sound_strength").performTouchInput { click() }
        compose.runOnIdle { assertEquals("The original has no strength", 1f, choice.strength, 0f) }
        compose.onNodeWithTag("sound_Slowed").performClick()
        compose.onNodeWithTag("sound_strength").performTouchInput { click() }
        compose.runOnIdle { assertEquals(0.5f, choice.strength, 0.05f) }
    }

    @Test
    fun theOwnMixStartsFromThePresetAndStays() {
        compose.onNodeWithTag("sound_Slowed").performClick()
        compose.onNodeWithTag("sound_mix").performClick()
        compose.onNodeWithTag("sound_reverb").performTouchInput { swipeRight() }
        compose.runOnIdle {
            assertEquals(null, choice.preset)
            assertEquals(SoundPreset.Slowed.mix.speed, choice.mix.speed, 0.001f)
            assertTrue(choice.mix.reverb > 0.8f)
        }
        val made = choice.mix
        compose.onNodeWithTag("sound_mix").performClick()
        compose.onNodeWithTag("sound_name").assertTextEquals("Your mix")
        // Another record, and back: the mix is still there.
        compose.onNodeWithTag("sound_Workout").performClick()
        compose.runOnIdle { assertEquals(SoundPreset.Workout, choice.preset) }
        compose.onNodeWithTag("sound_Own").performClick()
        compose.runOnIdle { assertEquals(made, choice.mix) }
    }

    @Test
    fun theArrowGoesBackToTheOriginal() {
        compose.onNodeWithTag("sound_Slowed").performClick()
        compose.onNodeWithTag("sound_mix").performClick()
        compose.onNodeWithTag("sound_reset").performClick()
        compose.runOnIdle { assertFalse(choice.active) }
        compose.onNodeWithTag("sound_mix").performClick()
        compose.onNodeWithTag("sound_name").assertTextEquals("Original")
    }

    @Test
    fun holdingTheRecordPlaysTheOriginal() {
        compose.onNodeWithTag("sound_Original").performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(listOf(true, false), compared) }
    }
}
