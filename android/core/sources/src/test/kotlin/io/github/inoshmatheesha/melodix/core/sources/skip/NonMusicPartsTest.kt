package io.github.inoshmatheesha.melodix.core.sources.skip

import org.junit.Assert.assertEquals
import org.junit.Test

class NonMusicPartsTest {

    @Test
    fun `hash prefix is the first 4 hex characters of the id's SHA-256`() {
        assertEquals("f1d9", NonMusicParts.hashPrefix("kJQP7kiw5Fk"))
        assertEquals("6db9", NonMusicParts.hashPrefix("sOnqjkJTMaA"))
    }

    @Test
    fun `only the asked video's trusted parts, sorted and joined`() {
        val body = """
            [
              {"videoID":"other","segments":[{"segment":[0,50],"votes":5}]},
              {"videoID":"kJQP7kiw5Fk","hash":"f1d9","segments":[
                {"category":"music_offtopic","segment":[249.38,281.521],"votes":4,"videoDuration":281.521,"locked":1},
                {"category":"music_offtopic","segment":[0,21.808434],"votes":41,"videoDuration":282,"locked":1},
                {"category":"music_offtopic","segment":[21.9,25.0],"votes":0,"videoDuration":282},
                {"category":"music_offtopic","segment":[100,130],"votes":-2,"videoDuration":282},
                {"category":"music_offtopic","segment":[140,140.5],"votes":3,"videoDuration":282}
              ]}
            ]
        """.trimIndent()
        assertEquals(
            listOf(NonMusicPart(0, 25_000, 282_000), NonMusicPart(249_380, 281_521, 281_521)),
            NonMusicParts.parse(body, "kJQP7kiw5Fk"),
        )
    }

    @Test
    fun `no parts for an unknown video or a strange answer`() {
        assertEquals(emptyList<NonMusicPart>(), NonMusicParts.parse("""[{"videoID":"x","segments":[]}]""", "y"))
        assertEquals(emptyList<NonMusicPart>(), NonMusicParts.parse("""{"error":1}""", "y"))
    }
}
