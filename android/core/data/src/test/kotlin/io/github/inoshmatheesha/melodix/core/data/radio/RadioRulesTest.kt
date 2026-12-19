package io.github.inoshmatheesha.melodix.core.data.radio

import io.github.inoshmatheesha.melodix.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioRulesTest {

    private fun t(id: String, title: String = id, artist: String = "A$id") = Track("yt:$id", title, listOf(artist))

    @Test
    fun stationsSitWhereTheyDoOnWindows() {
        assertEquals(88.1f, RadioDial.frequencyOf("you"))
        assertEquals(94.3f, RadioDial.frequencyOf("mood:sinhala"))
        assertEquals(106.7f, RadioDial.frequencyOf("mood:love"))
        // Any other station: on the band, in steps of 0.2, always the same place.
        for (id in listOf("artist:bns", "artist:taylor swift", "song:x")) {
            val f = RadioDial.frequencyOf(id)
            assertTrue(f in 87.5f..107.9f)
            assertEquals(0, (Math.round((f - 87.5f) * 10) % 2))
            assertEquals(f, RadioDial.frequencyOf(id))
        }
        // FNV-1a of "artist:taylor swift" is 0xD0AF614C; % 103 = 60, so 87.5 + 12.0 (as the desktop app works it out).
        assertEquals(99.5f, RadioDial.frequencyOf("artist:taylor swift"))
    }

    @Test
    fun nearestStationWins() {
        val a = Station("you", "You", "", StationKind.You)
        val b = Station("mood:focus", "Focus", "", StationKind.Mood)
        assertEquals("you", RadioDial.nearest(listOf(a, b), 90f)?.id)
        assertEquals("mood:focus", RadioDial.nearest(listOf(a, b), 96f)?.id)
    }

    @Test
    fun eachModeGrowsFromItsOwnSeeds() {
        val seeds = (1..6).map { t("s$it") }
        val recent = (1..4).map { t("r$it") }
        assertEquals(seeds.take(4), RadioRules.pickSeeds(Station.FAMILIAR, seeds, recent))
        assertEquals(seeds.take(3) + listOf(recent[3], recent[2]), RadioRules.pickSeeds(Station.BALANCED, seeds, recent))
        assertEquals(listOf(recent[3], recent[2], recent[1], seeds[0]), RadioRules.pickSeeds(Station.DISCOVER, seeds, recent))
        // Nothing to grow from but what played.
        assertEquals(recent, RadioRules.pickSeeds(Station.FAMILIAR, emptyList(), recent))
    }

    @Test
    fun blendDealsLikeCards() {
        val p1 = listOf(t("a1"), t("a2"), t("a3"))
        val p2 = listOf(t("b1"), t("b2"))
        assertEquals(listOf("a1", "b1", "a2", "b2", "a3"), RadioRules.blend(listOf(p1, p2), 10).map { it.title })
        // The same song from another upload ("(Official Video)") comes once.
        val dup = listOf(t("x", "Song (Official Video)", "Z"), t("y", "Song", "Z"))
        assertEquals(1, RadioRules.blend(listOf(dup), 10).size)
    }

    @Test
    fun batchLeavesOutQueuedMutedAndHeard() {
        val songs = listOf(t("1"), t("2", artist = "Muted One"), t("3"), t("4"))
        val queued = listOf(t("1"))
        val heard = setOf("yt:3")
        assertEquals(listOf("yt:3", "yt:4"), RadioRules.batch(Station.BALANCED, songs, queued, listOf("muted one"), heard, emptyList(), 10).map { it.id })
        assertEquals(listOf("yt:4"), RadioRules.batch(Station.DISCOVER, songs, queued, listOf("muted one"), heard, emptyList(), 10).map { it.id })
    }

    @Test
    fun familiarPutsYourOwnSongInEveryThirdPlace() {
        val songs = (1..6).map { t("n$it") }
        val own = listOf(t("o1"), t("o2"))
        val out = RadioRules.batch(Station.FAMILIAR, songs, emptyList(), emptyList(), emptySet(), own, 20).map { it.title }
        assertEquals(listOf("n1", "n2", "o1", "n3", "n4", "n5", "o2", "n6"), out)
    }

    @Test
    fun steeringChangesSeedsAndMutes() {
        val st = Station("mood:chill", "Chill", "", StationKind.Mood, seeds = (1..6).map { t("s$it") }, muted = listOf("ax"))
        val more = RadioRules.moreLike(st, t("x"))
        assertEquals("yt:x", more.seeds.first().id)
        assertEquals(Station.MAX_SEEDS, more.seeds.size)
        assertFalse("ax" in more.muted)

        val less = RadioRules.lessOf(st, t("s2"))
        assertTrue("as2" in less.muted)
        assertFalse(less.seeds.any { it.id == "yt:s2" })
    }
}
