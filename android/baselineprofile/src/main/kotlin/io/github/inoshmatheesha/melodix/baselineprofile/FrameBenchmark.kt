package io.github.inoshmatheesha.melodix.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Frame times while scrolling, dragging and moving between screens.
 *
 * The target is 120 fps: every frame's work (frameDurationCpuMs) must fit in 8.3 ms,
 * and no frame may miss its deadline (frameOverrunMs above 0 is a janky frame).
 *
 * Run: ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class FrameBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    /** Home: the search pill morphing into the island, then flings through the rows. */
    @Test
    fun scrollHome() = frames { scrollHome() }

    /** The bottom tabs, Now Playing opening, and its queue unfolding in place. */
    @Test
    fun screenTransitions() = frames {
        switchTabs()
        nowPlaying()
    }

    /** Dragging songs in the queue by their handles. */
    @Test
    fun dragQueue() = frames { dragQueue() }

    private fun frames(journey: MacrobenchmarkScope.() -> Unit) = rule.measureRepeated(
        packageName = targetPackage,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Require),
        startupMode = StartupMode.WARM,
        iterations = 5,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            backToHome()
            ensureQueue()
        },
        measureBlock = journey,
    )
}
