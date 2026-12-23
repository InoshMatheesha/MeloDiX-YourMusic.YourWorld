package io.github.inoshmatheesha.melodix.core.player

import io.github.inoshmatheesha.melodix.core.player.CrossfadeRules.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CrossfadeRulesTest {

    @Test
    fun fadeFollowsTheSettingButNeverMoreThanAThirdOfTheSong() {
        assertEquals(6_000L, CrossfadeRules.fadeMsFor(6_000, 200_000))
        assertEquals(12_000L, CrossfadeRules.fadeMsFor(12_000, 200_000))
        // A 31 s song fades for at most ~10 s.
        assertEquals(10_333L, CrossfadeRules.fadeMsFor(12_000, 31_000))
    }

    @Test
    fun noFadeWhenOffOrForShortSongs() {
        assertEquals(0L, CrossfadeRules.fadeMsFor(0, 200_000))
        assertEquals(0L, CrossfadeRules.fadeMsFor(6_000, 20_000))
    }

    @Test
    fun phasesFollowTheTimeLeft() {
        val fade = 6_000L
        assertEquals(Phase.Wait, CrossfadeRules.phase(leftMs = 60_000, fadeMs = fade))
        assertEquals(Phase.Wait, CrossfadeRules.phase(leftMs = fade + CrossfadeRules.PREPARE_LEAD_MS + 1, fadeMs = fade))
        assertEquals(Phase.Prepare, CrossfadeRules.phase(leftMs = fade + CrossfadeRules.PREPARE_LEAD_MS, fadeMs = fade))
        assertEquals(Phase.Prepare, CrossfadeRules.phase(leftMs = fade + 1, fadeMs = fade))
        assertEquals(Phase.Fade, CrossfadeRules.phase(leftMs = fade, fadeMs = fade))
        // A fade that could not start in time may start late, but not at the very end.
        assertEquals(Phase.Fade, CrossfadeRules.phase(leftMs = CrossfadeRules.MIN_FADE_MS, fadeMs = fade))
        assertEquals(Phase.TooLate, CrossfadeRules.phase(leftMs = CrossfadeRules.MIN_FADE_MS - 1, fadeMs = fade))
        assertEquals(Phase.TooLate, CrossfadeRules.phase(leftMs = 0, fadeMs = fade))
    }

    @Test
    fun theTailsLeadIsOnlyTrustedWhenTheChecksAgree() {
        assertEquals(-9_600L, CrossfadeRules.steadyLead(listOf(-9_600, -9_601, -9_599, -9_600)))
        assertNull(CrossfadeRules.steadyLead(listOf(-9_600, -9_600, -8_576, -9_600)))
        assertNull(CrossfadeRules.steadyLead(emptyList()))
    }

    @Test
    fun curvesStartAndEndInTheRightPlaceAndKeepThePower() {
        assertEquals(0f, CrossfadeRules.fadeIn(0f), 1e-6f)
        assertEquals(1f, CrossfadeRules.fadeIn(1f), 1e-6f)
        assertEquals(1f, CrossfadeRules.fadeOut(0f), 1e-6f)
        assertEquals(0f, CrossfadeRules.fadeOut(1f), 1e-6f)
        for (i in 0..10) {
            val p = i / 10f
            val power = CrossfadeRules.fadeIn(p).let { it * it } + CrossfadeRules.fadeOut(p).let { it * it }
            assertEquals(1f, power, 1e-5f)
        }
        // Out of range is clamped.
        assertEquals(1f, CrossfadeRules.fadeIn(3f), 1e-6f)
    }
}
