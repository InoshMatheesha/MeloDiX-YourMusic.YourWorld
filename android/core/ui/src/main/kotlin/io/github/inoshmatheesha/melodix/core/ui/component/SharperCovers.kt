package io.github.inoshmatheesha.melodix.core.ui.component

import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.size.Dimension
import java.util.concurrent.ConcurrentHashMap

/**
 * Part of the app's image loader: when a cover is drawn bigger than its image, loads
 * a sharper version of the same picture instead ([CoverUrls]). Small covers in lists
 * keep their small, quick images. If the sharp one does not exist, the next one is
 * tried, then the original, and the video is remembered so it is not asked again.
 */
object SharperCovers : Interceptor {

    // Videos with no sharp thumbnail (asked once per run).
    private val noSharpThumb = ConcurrentHashMap.newKeySet<String>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val url = chain.request.data as? String ?: return chain.proceed()
        val width = (chain.size.width as? Dimension.Pixels)?.px ?: return chain.proceed()
        val videoId = CoverUrls.videoIdOf(url)
        if (videoId != null && videoId in noSharpThumb) return chain.proceed()
        for (better in CoverUrls.sharper(url, width)) {
            val result = chain.withRequest(chain.request.newBuilder().data(better).build()).proceed()
            if (result is SuccessResult) return result
        }
        if (videoId != null) noSharpThumb += videoId
        return chain.proceed()
    }
}
