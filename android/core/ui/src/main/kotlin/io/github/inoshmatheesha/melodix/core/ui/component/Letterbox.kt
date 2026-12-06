package io.github.inoshmatheesha.melodix.core.ui.component

import android.graphics.Bitmap
import android.os.Build
import coil3.size.Size
import coil3.transform.Transformation

/**
 * Finds the black bars around a picture (a "letterbox").
 *
 * YouTube's usual thumbnail is a 4:3 image with black bars above and below the 16:9
 * video frame. Cropped to a round or square cover, the bars stay in and the picture
 * looks cut and off-centre. Trimming them first makes every cover fill its shape.
 */
internal object Letterbox {

    /** Darker than this (0..255 brightness) counts as bar. */
    private const val DARK = 22

    /** Share of a line's samples that must be dark for the line to be bar. */
    private const val DARK_SHARE = 0.96f

    /** Thinner bars than this share of the picture are left alone (not worth a trim). */
    private const val MIN_BAR = 0.03f

    /** How many points of each line are checked. */
    private const val SAMPLES = 64

    /** True when [line] (ARGB pixels) is almost all near-black. */
    fun isDarkLine(line: IntArray): Boolean {
        if (line.isEmpty()) return false
        val step = maxOf(1, line.size / SAMPLES)
        var checked = 0
        var dark = 0
        var i = 0
        while (i < line.size) {
            val p = line[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            if ((r * 299 + g * 587 + b * 114) / 1000 < DARK) dark++
            checked++
            i += step
        }
        return dark >= checked * DARK_SHARE
    }

    /**
     * The part of a [width] × [height] picture inside its bars, as
     * intArrayOf(left, top, right, bottom) with right and bottom exclusive. Null when
     * there are no bars to trim.
     *
     * Only real letterbox bars are trimmed: the same thickness on both sides, and no
     * more than a quarter of the picture each. So a cover that is simply dark at the
     * top, or dark all over, is left as the artist made it.
     */
    fun contentBounds(width: Int, height: Int, rowIsDark: (y: Int) -> Boolean, columnIsDark: (x: Int) -> Boolean): IntArray? {
        if (width < 8 || height < 8) return null
        val (top, bottom) = trimEnds(height, rowIsDark) ?: (0 to height)
        val (left, right) = trimEnds(width, columnIsDark) ?: (0 to width)
        if (top == 0 && bottom == height && left == 0 && right == width) return null
        return intArrayOf(left, top, right, bottom)
    }

    /** Matching bars at both ends of a [size]-long side: where the picture starts and ends. */
    private fun trimEnds(size: Int, isDark: (Int) -> Boolean): Pair<Int, Int>? {
        val limit = size / 4
        var start = 0
        while (start <= limit && isDark(start)) start++
        var end = size
        while (size - end <= limit && isDark(end - 1)) end--
        val startBar = start
        val endBar = size - end
        val tooThin = size * MIN_BAR
        val tooThick = startBar > limit || endBar > limit
        val uneven = kotlin.math.abs(startBar - endBar) > size * UNEVEN
        if (startBar < tooThin || endBar < tooThin || tooThick || uneven) return null
        return start to end
    }

    /** How different (share of the side) the two bars may be and still be a letterbox. */
    private const val UNEVEN = 0.04f
}

/**
 * The Coil step that cuts a cover's black bars away before it is cropped to its shape.
 * Runs off the main thread while the image loads; the result is cached like the image.
 */
internal object TrimLetterbox : Transformation() {

    override val cacheKey: String = "melodix.trimLetterbox"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && input.config == Bitmap.Config.HARDWARE) {
            input.copy(Bitmap.Config.ARGB_8888, false) ?: return input
        } else {
            input
        }
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        val column = IntArray(h)
        val bounds = Letterbox.contentBounds(
            width = w,
            height = h,
            rowIsDark = { y ->
                bitmap.getPixels(row, 0, w, 0, y, w, 1)
                Letterbox.isDarkLine(row)
            },
            columnIsDark = { x ->
                bitmap.getPixels(column, 0, 1, x, 0, 1, h)
                Letterbox.isDarkLine(column)
            },
        ) ?: return bitmap
        val (left, top, right, bottom) = bounds.toList()
        return Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
    }
}

/**
 * Sharper versions of cover images, for covers drawn bigger than the image is.
 *
 * - YouTube's small thumbnails (hqdefault is 480 × 360 with black bars, so only a
 *   270 px square is left once the bars are cut; "?sqp=" links are shrunk copies)
 *   have the same picture as "hq720" (1280 × 720, no bars), or "sddefault" (640 × 480)
 *   for older videos.
 * - Google-hosted covers (YouTube Music) come in any size: "=w544-h544" becomes
 *   "=w1080-h1080" for a big cover.
 */
internal object CoverUrls {

    private val youTubeThumb = Regex("""^https://i\.ytimg\.com/vi(?:_webp)?/([A-Za-z0-9_-]{11})/([A-Za-z0-9_]+)\.(?:jpg|webp)(\?.*)?$""")
    private val googleSize = Regex("""=w(\d+)-h(\d+)(?=[^/=]*$)""")
    private val googleSquare = Regex("""=s(\d+)(?=[^/=]*$)""")

    /** What a small YouTube thumbnail shows once its bars are cut: covers this wide or less are fine with it. */
    const val SMALL_THUMB_PX = 270

    /** Google-hosted covers are asked for at this size when 544 is not enough. */
    private const val BIG_PX = 1080
    private const val USUAL_PX = 544

    /**
     * Better links for [url] drawn [widthPx] wide, best first; empty when [url] is
     * already sharp enough. Callers fall back to the next one (and to [url]) on an error.
     */
    fun sharper(url: String, widthPx: Int): List<String> {
        youTubeThumb.matchEntire(url)?.let { m ->
            val (id, name, query) = m.destructured
            // Full-size hq720 and maxresdefault are already sharp.
            if (query.isEmpty() && (name == "hq720" || name == "maxresdefault")) return emptyList()
            if (widthPx <= SMALL_THUMB_PX && query.isEmpty()) return emptyList()
            val base = "https://i.ytimg.com/vi/$id/"
            return listOf(base + "hq720.jpg", base + "sddefault.jpg")
        }
        if (widthPx <= USUAL_PX || !(url.contains("googleusercontent.com") || url.contains("ggpht.com"))) return emptyList()
        googleSize.find(url)?.let { m ->
            if (m.groupValues[1].toInt() >= widthPx) return emptyList()
            return listOf(url.replaceRange(m.range, "=w$BIG_PX-h$BIG_PX"))
        }
        googleSquare.find(url)?.let { m ->
            if (m.groupValues[1].toInt() >= widthPx) return emptyList()
            return listOf(url.replaceRange(m.range, "=s$BIG_PX"))
        }
        return emptyList()
    }

    /** The YouTube video id of a thumbnail link, or null. */
    fun videoIdOf(url: String): String? = youTubeThumb.matchEntire(url)?.groupValues?.get(1)
}
