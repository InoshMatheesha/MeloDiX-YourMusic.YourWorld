package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
                        playing = true,
                        level = { 0.5f },
                        waveFrom = Color.White,
                        waveTo = Color.White,
                        actions = SoundActions(
                            pick = { choice = choice.copy(preset = it, strength = 1f) },
                            strength = { choice = choice.copy(strength = it) },
                            tune = { change -> choice = SoundChoice(own = change(choice.mix)) },
                            reset = { choice = SoundChoice() },
                            compare = { compared += it },
                        ),
                        onDismiss = {},
                    )
                }
            }
        }
    }

    @Test
    fun aCardTurnsOnAndOffAgain() {
        compose.onNodeWithTag("sound_name").assertTextEquals("Original")
        compose.onNodeWithTag("sound_SlowedReverb").performClick().assertIsSelected()
        compose.onNodeWithTag("sound_name").assertTextEquals("Slowed + reverb")
        compose.onNodeWithTag("sound_Nightcore").performClick().assertIsSelected()
        compose.onNodeWithTag("sound_SlowedReverb").assertIsNotSelected()
        compose.onNodeWithTag("sound_Nightcore").performClick().assertIsNotSelected()
        assertFalse(choice.active)
    }

    @Test
    fun theStrengthAndTheArrow() {
        compose.onNodeWithText("Tone").performClick()
        compose.onNodeWithTag("sound_DeepBass").performClick()
        compose.onNodeWithTag("sound_strength").performTouchInput { down(center); up() }
        compose.runOnIdle { assertEquals(0.5f, choice.strength, 0.05f) }
        compose.onNodeWithTag("sound_reset").performClick()
        compose.runOnIdle { assertFalse(choice.active) }
    }

    @Test
    fun theOwnMixStartsFromThePreset() {
        compose.onNodeWithTag("sound_Slowed").performClick()
        compose.onNodeWithText("Yours").performClick()
        compose.onNodeWithTag("sound_reverb").performTouchInput { swipeRight() }
        compose.onNodeWithTag("sound_name").assertTextEquals("Your mix")
        compose.runOnIdle {
            assertEquals(null, choice.preset)
            assertEquals(SoundPreset.Slowed.mix.speed, choice.mix.speed, 0.001f)
            assertTrue(choice.mix.reverb > 0.8f)
        }
    }

    @Test
    fun holdingTheWavePlaysTheOriginal() {
        compose.onNodeWithTag("sound_wave").performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(listOf(true, false), compared) }
    }
}
