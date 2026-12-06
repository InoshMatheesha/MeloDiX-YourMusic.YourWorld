package io.github.inoshmatheesha.melodix.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import io.github.inoshmatheesha.melodix.core.ui.theme.AccentColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The colour of a cover, for the glow behind Now Playing (like the old app, where the
 * page takes the cover's colour).
 */
internal object CoverColor {

    private const val HUE_BINS = 12

    /**
     * The main vivid colour of an image, as ARGB, or null when the image is all grey,
     * black or white. Pixels are grouped by hue; the group with the most strong,
     * bright colour wins, and its average is returned.
     */
    fun vividColorOf(pixels: IntArray): Int? = paletteOf(pixels)?.first()

    /**
     * The cover's two main vivid colours (for the gradient behind Now Playing): the
     * strongest hue group, then the strongest other one (purple and pink, blue and
     * teal...). With only one colour, it is used twice.
     */
    fun paletteOf(pixels: IntArray): IntArray? {
        val weight = DoubleArray(HUE_BINS)
        val red = DoubleArray(HUE_BINS)
        val green = DoubleArray(HUE_BINS)
        val blue = DoubleArray(HUE_BINS)
        for (pixel in pixels) {
            if ((pixel ushr 24) < 128) continue // see-through
            val r = (pixel shr 16 and 0xFF) / 255.0
            val g = (pixel shr 8 and 0xFF) / 255.0
            val b = (pixel and 0xFF) / 255.0
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val saturation = if (max == 0.0) 0.0 else (max - min) / max
            if (max < 0.15 || saturation < 0.2) continue // too dark or too grey to tint with
            val bin = (hueOf(r, g, b, max, min) / 360.0 * HUE_BINS).toInt().coerceIn(0, HUE_BINS - 1)
            val w = saturation * max
            weight[bin] += w
            red[bin] += r * w
            green[bin] += g * w
            blue[bin] += b * w
        }
        val best = weight.indices.maxBy { weight[it] }
        if (weight[best] <= 0.0) return null
        fun colorOf(bin: Int): Int {
            fun channel(sum: Double) = (sum / weight[bin] * 255).roundToInt().coerceIn(0, 255)
            return (0xFF shl 24) or (channel(red[bin]) shl 16) or (channel(green[bin]) shl 8) or channel(blue[bin])
        }
        val second = weight.indices.filter { it != best }.maxByOrNull { weight[it] }
            ?.takeIf { weight[it] >= weight[best] * 0.08 }
        return intArrayOf(colorOf(best), colorOf(second ?: best))
    }

    /** Hue in degrees, 0..360. */
    private fun hueOf(r: Double, g: Double, b: Double, max: Double, min: Double): Double {
        val d = max - min
        if (d == 0.0) return 0.0
        val h = when (max) {
            r -> ((g - b) / d).mod(6.0)
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        }
        return h * 60
    }

    // Colours already worked out, so reopening Now Playing shows the glow at once.
    // Used from the main thread only.
    private val cache = object : LinkedHashMap<String, IntArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>) = size > 64
    }

    fun cached(url: String): CoverColors? = cache[url]?.let { CoverColors(Color(it[0]), Color(it[1])) }

    fun remember(url: String, palette: IntArray) {
        cache[url] = palette
    }
}

/** A cover's main colour and a second one for the gradient. */
@androidx.compose.runtime.Immutable
internal data class CoverColors(val main: Color, val second: Color)

/** Kept for the callers that want only the main colour. */
@Composable
internal fun rememberCoverColor(url: String?): Color? = rememberCoverColors(url)?.main


/**
 * The vivid colour of the cover at [url], or null (no cover, a grey cover, or still
 * working it out). It reads a tiny copy of the cover off the main thread.
 */
@Composable
internal fun rememberCoverColors(url: String?): CoverColors? {
    val context = LocalContext.current
    var color by remember(url) { mutableStateOf(url?.let(CoverColor::cached)) }
    LaunchedEffect(url) {
        if (url == null || color != null) return@LaunchedEffect
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(SAMPLE_PX)
            .allowHardware(false) // the pixels must be readable
            .build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@LaunchedEffect
        val argb = try {
            withContext(Dispatchers.Default) {
                val bitmap = result.image.toBitmap()
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                CoverColor.paletteOf(pixels)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return@LaunchedEffect
        CoverColor.remember(url, argb)
        color = CoverColors(Color(argb[0]), Color(argb[1]))
    }
    return color
}

private const val SAMPLE_PX = 48

/**
 * The app's accent hue when "accent from cover" is on: the hue of the cover at [url],
 * rounded a little (so near-identical covers do not recolour the app). Null for no
 * song. While a new cover is being read, the last accent stays (no flash of the default).
 */
@Composable
fun rememberCoverAccentHue(url: String?): Float? {
    val colors = rememberCoverColors(url)
    var hue by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(url, colors) {
        when {
            url == null -> hue = null
            colors != null -> hue = AccentColors.hueOf(colors.main)?.let { (it / HUE_STEP).roundToInt() * HUE_STEP }
        }
    }
    return hue
}

private const val HUE_STEP = 5f
