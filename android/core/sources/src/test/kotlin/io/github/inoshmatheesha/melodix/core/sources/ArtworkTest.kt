package io.github.inoshmatheesha.melodix.core.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.Image.ResolutionLevel

class ArtworkTest {

    private fun image(url: String, size: Int) = Image(url, size, size, ResolutionLevel.UNKNOWN)

    @Test
    fun picksTheSmallestImageThatIsBigEnough() {
        val images = listOf(image("https://i/60", 60), image("https://i/1200", 1200), image("https://i/600", 600))
        assertEquals("https://i/600", Artwork.best(images))
    }

    @Test
    fun picksTheBiggestWhenAllAreSmall() {
        val images = listOf(image("https://i/60", 60), image("https://i/226", 226))
        assertEquals("https://i/226", Artwork.best(images))
    }

    @Test
    fun noImagesMeansNoArtwork() {
        assertNull(Artwork.best(emptyList()))
    }

    @Test
    fun resizesGoogleImages() {
        val url = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj"
        assertEquals("https://lh3.googleusercontent.com/abc=w544-h544-l90-rj", Artwork.resize(url))
    }

    @Test
    fun leavesOtherHostsAlone() {
        val url = "https://i.ytimg.com/vi/x/hqdefault.jpg"
        assertEquals(url, Artwork.resize(url))
    }
}
