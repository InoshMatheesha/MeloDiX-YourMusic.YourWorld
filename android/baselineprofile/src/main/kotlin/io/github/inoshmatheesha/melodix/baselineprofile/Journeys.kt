package io.github.inoshmatheesha.melodix.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until

/** The app under test. The baselineprofile plugin passes its id; the fallback is the release id. */
val targetPackage: String =
    InstrumentationRegistry.getArguments().getString("targetAppId") ?: "io.github.inoshmatheesha.melodix"

private const val TIMEOUT = 5_000L

/** Waits until the Home screen is on screen (the app is usable). */
fun MacrobenchmarkScope.waitForHome() {
    device.wait(Until.hasObject(By.res("screen_home")), TIMEOUT)
}

/** Taps something by its tag and waits for the screen it opens. */
fun MacrobenchmarkScope.open(tag: String, screenTag: String) {
    device.findObject(By.res(tag))?.click()
    device.wait(Until.hasObject(By.res(screenTag)), TIMEOUT)
    device.waitForIdle()
}

/** Back to Home from wherever we are, without leaving the app. */
fun MacrobenchmarkScope.backToHome() {
    repeat(4) {
        if (device.hasObject(By.res("screen_home")) && !device.hasObject(By.res("now_playing"))) return
        device.pressBack()
        device.waitForIdle()
    }
    waitForHome()
}

/** Flings the given screen's list down and back up, [times] times. */
fun MacrobenchmarkScope.scrollScreen(screenTag: String, times: Int = 1) {
    val list = device.findObject(By.res(screenTag)) ?: return
    // Keep clear of the system gesture areas at the edges.
    list.setGestureMargin(device.displayWidth / 5)
    repeat(times) {
        list.fling(Direction.DOWN)
        device.waitForIdle()
        list.fling(Direction.UP)
        device.waitForIdle()
    }
}

/**
 * Home: a slow drag first (the search pill morphs into the island and back, following
 * the finger), then flings through the rows.
 */
fun MacrobenchmarkScope.scrollHome() {
    waitForHome()
    val list = device.findObject(By.res("screen_home")) ?: return
    list.setGestureMargin(device.displayWidth / 5)
    list.scroll(Direction.DOWN, 0.6f, 1_500)
    device.waitForIdle()
    list.scroll(Direction.UP, 0.6f, 1_500)
    device.waitForIdle()
    scrollScreen("screen_home", times = 2)
}

/**
 * Radio: opened from the On-air button next to the greeting, the dial dragged across
 * the band (letting go tunes to the station there), the station rows flung through,
 * then back to Home.
 */
fun MacrobenchmarkScope.radio() {
    waitForHome()
    device.findObject(By.res("screen_home"))?.scroll(Direction.UP, 1f)
    open("home_radio", "screen_radio")
    device.findObject(By.res("radio_dial"))?.let { dial ->
        val b = dial.visibleBounds
        device.swipe(b.left + b.width() / 6, b.centerY(), b.right - b.width() / 6, b.centerY(), 40)
        device.waitForIdle()
    }
    scrollScreen("screen_radio")
    device.pressBack()
    waitForHome()
}

/** The bottom tabs, one after another, then back to Home. */
fun MacrobenchmarkScope.switchTabs() {
    for (tab in listOf("playlists", "queue", "wrapped")) {
        open("tab_$tab", "screen_$tab")
    }
    open("tab_home", "screen_home")
}

/** Opens Now Playing from the mini player, shows the queue in place, then closes both. */
fun MacrobenchmarkScope.nowPlaying() {
    if (!device.hasObject(By.res("mini_player"))) return
    open("mini_player", "now_playing")
    device.wait(Until.hasObject(By.res("now_playing_queue")), TIMEOUT)
    open("now_playing_queue", "queue_list")
    device.findObject(By.res("queue_list"))?.let { list ->
        list.setGestureMargin(device.displayWidth / 5)
        list.fling(Direction.DOWN)
        device.waitForIdle()
    }
    backToHome()
}

/**
 * The Queue tab: drags the first song's handle down three rows, slowly like a finger,
 * then drags it back, so the queue ends where it started.
 */
fun MacrobenchmarkScope.dragQueue() {
    open("tab_queue", "screen_queue")
    repeat(2) {
        dragHandle(index = 0, rows = 3)
        dragHandle(index = 3, rows = -3)
    }
}

private fun MacrobenchmarkScope.dragHandle(index: Int, rows: Int) {
    // The rows can move while we look (a song ends), so read their places in one go
    // and try again if one went stale.
    val places = repeatUntilRead {
        device.findObjects(By.res("queue_handle")).map { it.visibleBounds }.sortedBy { it.top }
    } ?: return
    if (places.size < 2) return
    val start = places.getOrNull(index) ?: return
    val rowHeight = places[1].centerY() - places[0].centerY()
    // About 5 ms a step: 120 steps is a 0.6 s drag.
    device.drag(start.centerX(), start.centerY(), start.centerX(), start.centerY() + rows * rowHeight, 120)
    device.waitForIdle()
}

/** Runs [read] up to three times while the screen changes under it. */
private fun <T> MacrobenchmarkScope.repeatUntilRead(read: () -> T): T? {
    repeat(3) {
        try {
            return read()
        } catch (_: StaleObjectException) {
            device.waitForIdle()
        }
    }
    return null
}

/**
 * A fresh install has nothing playing, so there is no mini player and no queue to drag.
 * This plays a searched song (autoplay then fills the queue) and waits for the queue.
 * It does nothing when a queue is already there.
 */
fun MacrobenchmarkScope.ensureQueue() {
    waitForHome()
    if (device.hasObject(By.res("mini_player"))) return
    open("search_bar", "screen_search")
    device.findObject(By.res("search_field"))?.text = "linkin park"
    device.pressEnter()
    device.wait(Until.hasObject(By.res("search_song")), 15_000)
    device.findObject(By.res("search_song"))?.click()
    device.wait(Until.hasObject(By.res("mini_player")), 15_000)
    backToHome()
    // Autoplay adds the next songs once the first one has started.
    open("tab_queue", "screen_queue")
    device.wait(Until.hasObject(By.res("queue_handle")), 30_000)
    open("tab_home", "screen_home")
}

/** Search: open it, type a word, then go back to Home. */
fun MacrobenchmarkScope.search() {
    open("search_bar", "screen_search")
    device.findObject(By.res("search_field"))?.text = "linkin park"
    device.wait(Until.hasObject(By.res("suggestion")), TIMEOUT)
    device.waitForIdle()
    backToHome()
}

/** Settings from the More sheet: scroll it, then back. */
fun MacrobenchmarkScope.settings() {
    open("tab_more", "more_sheet")
    open("more_settings", "screen_settings")
    scrollScreen("screen_settings")
    backToHome()
}

/** Everything people do most: the Baseline Profile records the code these touch. */
fun MacrobenchmarkScope.mainJourney() {
    scrollHome()
    radio()
    switchTabs()
    nowPlaying()
    dragQueue()
    open("tab_home", "screen_home")
    search()
    settings()
}
