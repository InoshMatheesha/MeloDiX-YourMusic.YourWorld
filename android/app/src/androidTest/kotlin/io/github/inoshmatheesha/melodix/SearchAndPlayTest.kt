package io.github.inoshmatheesha.melodix

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The main journey from start to end, against the real YouTube Music: search, tap a
 * song, the mini player appears, Now Playing opens and its queue fills up. Needs the phone or emulator to be online.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SearchAndPlayTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun searchPlayThenOpenNowPlayingAndQueue() {
        compose.onNodeWithTag("search_bar").performClick()
        compose.onNodeWithTag("search_field").performTextInput("Linkin Park Numb")
        compose.onNodeWithTag("search_field").performImeAction()

        compose.waitUntilAtLeastOneExists(hasTestTag("search_song"), timeoutMillis = 20_000)
        compose.onAllNodesWithTag("search_song").onFirst().performClick()

        compose.waitUntilExactlyOneExists(hasTestTag("mini_player"), timeoutMillis = 20_000)
        compose.onNodeWithTag("mini_player").assertIsDisplayed()

        // The mini player opens Now Playing, and Queue turns it into the queue: the songs
        // autoplay added after the one we tapped show under "Autoplay: more like this".
        compose.onNodeWithTag("mini_player").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("now_playing_title"), timeoutMillis = 5_000)
        compose.onNodeWithTag("now_playing_queue").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("queue_sheet"), timeoutMillis = 5_000)
        compose.waitUntilAtLeastOneExists(hasTestTag("queue_row"), timeoutMillis = 20_000)
        compose.waitUntilExactlyOneExists(hasTestTag("queue_autoplay"), timeoutMillis = 5_000)
        compose.onNodeWithTag("queue_autoplay_toggle").assertIsSelected()

        // Queue again goes back to the player; then close Now Playing: the app is back
        // with its mini player.
        compose.onNodeWithTag("now_playing_queue").performClick()
        compose.waitUntilDoesNotExist(hasTestTag("queue_sheet"), timeoutMillis = 5_000)
        compose.onNodeWithTag("now_playing_close").performClick()
        compose.waitUntilDoesNotExist(hasTestTag("now_playing"), timeoutMillis = 5_000)
        compose.onNodeWithTag("mini_player").assertIsDisplayed()
    }
}
