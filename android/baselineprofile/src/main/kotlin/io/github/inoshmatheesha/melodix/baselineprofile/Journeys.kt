package io.github.inoshmatheesha.melodix.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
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

/**
 * Makes gestures on [list] start and end clear of the screen's edges (the system's gestures),
 * the search pill, the mini player and the tab bar: a drag that starts on the tab bar
 * switches tabs instead of scrolling.
 */
private fun MacrobenchmarkScope.keepOffTheBars(list: UiObject2) {
    val side = device.displayWidth / 5
    list.setGestureMargins(side, device.displayHeight / 6, side, device.displayHeight / 4)
}

/** Flings the given screen's list down and back up, [times] times. */
fun MacrobenchmarkScope.scrollScreen(screenTag: String, times: Int = 1) {
    val list = device.findObject(By.res(screenTag)) ?: return
    keepOffTheBars(list)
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
    keepOffTheBars(list)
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
    device.findObject(By.res("screen_home"))?.let {
        keepOffTheBars(it)
        it.scroll(Direction.UP, 1f)
    }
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
        keepOffTheBars(list)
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
 * This plays a searched song (autoplay then fills the queue) and waits for the queue. When
 * the search or the song does not come (offline, or YouTube turns this network away), it
 * plays the phone's own songs instead. It does nothing when a queue is already there.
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
    if (device.wait(Until.hasObject(By.res("queue_handle")), 20_000) != true) playLocalSongs()
    open("tab_home", "screen_home")
}

/** Plays the songs on the phone, if there are any (put a few in Music/ first). */
private fun MacrobenchmarkScope.playLocalSongs() {
    device.executeShellCommand("pm grant $targetPackage android.permission.READ_MEDIA_AUDIO")
    open("tab_more", "more_sheet")
    open("more_local", "screen_local")
    device.wait(Until.findObject(By.res("library_play")), TIMEOUT)?.click()
    device.wait(Until.hasObject(By.res("mini_player")), TIMEOUT)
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
    // From the sheet and back by the Home tab, the way most people leave it.
    open("tab_more", "more_sheet")
    open("more_settings", "screen_settings")
    open("tab_home", "screen_home")
}

/** The sheet that offers the optional account, from the circle beside the search pill. */
fun MacrobenchmarkScope.accountSheet() {
    if (!device.hasObject(By.res("account_circle"))) return
    device.findObject(By.res("account_circle"))?.click()
    device.waitForIdle()
    device.pressBack()
    waitForHome()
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
    accountSheet()
}
