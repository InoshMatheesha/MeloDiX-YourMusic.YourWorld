package io.github.inoshmatheesha.melodix.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class TabBarRulesTest {
    private val pool = listOf("liked", "local", "playlists", "queue", "downloads", "albums", "wrapped", "settings")
    private val default = listOf("playlists", "queue", "wrapped")

    @Test
    fun nothingSavedGivesTheDefault() {
        assertEquals(default, chosenTabs(null, pool, default))
        assertEquals(default, chosenTabs(emptyList(), pool, default))
    }

    @Test
    fun keepsTheSavedOrder() {
        assertEquals(listOf("liked", "queue", "wrapped"), chosenTabs(listOf("liked", "queue", "wrapped"), pool, default))
    }

    @Test
    fun dropsUnknownAndRepeatedPagesAndHome() {
        assertEquals(listOf("liked", "queue"), chosenTabs(listOf("home", "liked", "nope", "liked", "queue"), pool, default))
    }

    @Test
    fun keepsAtMostFour() {
        val saved = listOf("liked", "local", "playlists", "queue", "downloads")
        assertEquals(saved.take(4), chosenTabs(saved, pool, default))
    }

    @Test
    fun onlyInvalidPagesFallsBackToDefault() {
        assertEquals(default, chosenTabs(listOf("home", "nope"), pool, default))
    }

    @Test
    fun moreHasEveryPageNotInTheBarInPoolOrder() {
        assertEquals(
            listOf("local", "playlists", "downloads", "albums", "settings"),
            morePages(listOf("liked", "queue", "wrapped"), pool),
        )
    }
}
