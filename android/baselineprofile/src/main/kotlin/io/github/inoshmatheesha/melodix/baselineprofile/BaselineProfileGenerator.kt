package io.github.inoshmatheesha.melodix.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records which code the app runs at startup and in the main journeys, so it is
 * compiled ahead of time on install (faster start, fewer janky first frames).
 *
 * Run: ./gradlew :app:generateReleaseBaselineProfile  (with a phone/emulator connected)
 * The result is written to app/src/release/generated/baselineProfiles/ and committed.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(
        packageName = targetPackage,
        // Also write a startup profile, used to order the dex file for a faster cold start.
        includeInStartupProfile = true,
    ) {
        pressHome()
        startActivityAndWait()
        ensureQueue()
        mainJourney()
    }
}
