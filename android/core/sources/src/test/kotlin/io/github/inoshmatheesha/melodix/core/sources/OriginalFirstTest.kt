package io.github.inoshmatheesha.melodix.core.sources

import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginalFirstTest {

    private fun track(title: String) = Track(id = "yt:$title", title = title, artists = listOf("A"))

    @Test
    fun findsVariantWords() {
        assertEquals(setOf("remix"), OriginalFirst.variantsIn("Song (Remix)"))
        assertEquals(setOf("sped up"), OriginalFirst.variantsIn("Song - Sped Up"))
        assertEquals(setOf("slowed", "reverb"), OriginalFirst.variantsIn("song slowed + reverb"))
        assertTrue(OriginalFirst.variantsIn("Song (Official Audio)").isEmpty())
    }

    @Test
    fun wordsInsideOtherWordsDoNotCount() {
        // "live" in "Alive", "cover" in "Discover", "loop" in "Loophole".
        assertTrue(OriginalFirst.variantsIn("Alive").isEmpty())
        assertTrue(OriginalFirst.variantsIn("Discover").isEmpty())
        assertTrue(OriginalFirst.variantsIn("Loophole").isEmpty())
    }

    @Test
    fun aVariantTheUserAskedForIsWanted() {
        assertTrue(OriginalFirst.isUnwantedVariant(track("Song (Live)"), "song"))
        assertFalse(OriginalFirst.isUnwantedVariant(track("Song (Live)"), "song live"))
        assertFalse(OriginalFirst.isUnwantedVariant(track("Song"), "song"))
    }

    @Test
    fun rankPutsOriginalsFirstAndKeepsOrder() {
        val list = listOf(track("Song (Cover)"), track("Song"), track("Song (Karaoke)"), track("Song (Audio)"))
        val ranked = OriginalFirst.rank(list, "song").map { it.title }
        assertEquals(listOf("Song", "Song (Audio)", "Song (Cover)", "Song (Karaoke)"), ranked)
    }

    @Test
    fun originalsOnlyKeepsSomethingWhenAllAreVariants() {
        val variants = listOf(track("A (Remix)"), track("B (Live)"))
        assertEquals(variants, OriginalFirst.originalsOnly(variants))
        assertEquals(listOf("C"), OriginalFirst.originalsOnly(variants + track("C")).map { it.title })
    }
}
