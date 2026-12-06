package io.github.inoshmatheesha.melodix.core.ui.component

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding the black bars on covers (YouTube's 4:3 thumbnails of 16:9 videos). */
class LetterboxTest {

    private val black = 0xFF000000.toInt()
    private val nearBlack = 0xFF0A0A0A.toInt()
    private val skin = 0xFFD9A07A.toInt()

    /** A picture whose rows from [barTop] down to height - [barBottom] are coloured. */
    private fun bounds(width: Int, height: Int, barTop: Int, barBottom: Int, art: Int = skin): IntArray? =
        Letterbox.contentBounds(
            width = width,
            height = height,
            rowIsDark = { y -> y < barTop || y >= height - barBottom || art == black },
            // A column always crosses the coloured middle unless the art itself is dark.
            columnIsDark = { art == black },
        )

    @Test
    fun youTubeThumbnailBarsAreTrimmed() {
        // 480 × 360 with 45 px bars: the 16:9 picture is 480 × 270.
        assertArrayEquals(intArrayOf(0, 45, 480, 315), bounds(480, 360, barTop = 45, barBottom = 45))
    }

    @Test
    fun aCleanSquareCoverIsLeftAlone() {
        assertNull(bounds(500, 500, barTop = 0, barBottom = 0))
    }

    @Test
    fun aDarkStripOnOneSideIsArtNotABar() {
        assertNull(bounds(480, 360, barTop = 60, barBottom = 0))
    }

    @Test
    fun anAllDarkCoverIsLeftAlone() {
        assertNull(bounds(400, 400, barTop = 0, barBottom = 0, art = black))
    }

    @Test
    fun barsThickerThanAQuarterAreNotALetterbox() {
        assertNull(bounds(400, 400, barTop = 120, barBottom = 120))
    }

    @Test
    fun hairlineBarsAreNotWorthATrim() {
        assertNull(bounds(480, 360, barTop = 3, barBottom = 3))
    }

    @Test
    fun aLineIsDarkOnlyWhenNearlyAllOfItIs() {
        assertTrue(Letterbox.isDarkLine(IntArray(480) { nearBlack }))
        assertFalse(Letterbox.isDarkLine(IntArray(480) { if (it in 200..300) skin else black }))
    }
}

/** Sharper copies of covers drawn bigger than their image. */
class CoverUrlsTest {

    @Test
    fun aBigCoverGetsTheSharpYouTubeThumbnail() {
        org.junit.Assert.assertEquals(
            listOf("https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg", "https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg"),
            CoverUrls.sharper("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", widthPx = 800),
        )
    }

    @Test
    fun shrunkCopiesAreAlwaysSwapped() {
        // "?sqp=" links are YouTube's small resized copies, even of hq720.
        org.junit.Assert.assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg",
            CoverUrls.sharper("https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg?sqp=-oaymwEc&rs=AOn4", widthPx = 120).first(),
        )
        org.junit.Assert.assertEquals("dQw4w9WgXcQ", CoverUrls.videoIdOf("https://i.ytimg.com/vi_webp/dQw4w9WgXcQ/mqdefault.webp"))
    }

    @Test
    fun smallCoversKeepTheirQuickImage() {
        assertTrue(CoverUrls.sharper("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", widthPx = 126).isEmpty())
        assertTrue(CoverUrls.sharper("https://lh3.googleusercontent.com/abc=w544-h544-l90-rj", widthPx = 400).isEmpty())
    }

    @Test
    fun bigGoogleCoversAreAskedBigger() {
        org.junit.Assert.assertEquals(
            listOf("https://lh3.googleusercontent.com/abc=w1080-h1080-l90-rj"),
            CoverUrls.sharper("https://lh3.googleusercontent.com/abc=w544-h544-l90-rj", widthPx = 840),
        )
        org.junit.Assert.assertEquals(
            listOf("https://yt3.ggpht.com/xyz=s1080-c-k-c0x00ffffff-no-rj"),
            CoverUrls.sharper("https://yt3.ggpht.com/xyz=s88-c-k-c0x00ffffff-no-rj", widthPx = 600),
        )
    }

    @Test
    fun sharpOrOtherImagesAreLeftAsTheyAre() {
        assertTrue(CoverUrls.sharper("https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg", widthPx = 900).isEmpty())
        assertTrue(CoverUrls.sharper("content://media/external/audio/media/12", widthPx = 900).isEmpty())
    }
}
