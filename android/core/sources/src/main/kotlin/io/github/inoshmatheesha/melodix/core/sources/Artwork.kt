package io.github.inoshmatheesha.melodix.core.sources

import org.schabi.newpipe.extractor.Image

/** Picking and sizing cover images. */
internal object Artwork {

    /** Size we ask for: big enough for the Now Playing cover, small enough to load fast. */
    const val TARGET_PX = 544

    /**
     * The best image for our size: the smallest one at least [TARGET_PX] wide, else the
     * biggest. Google-hosted images are re-sized by URL so they are square and sharp.
     */
    fun best(images: List<Image>): String? {
        if (images.isEmpty()) return null
        val sorted = images.sortedBy { it.width.takeIf { w -> w > 0 } ?: Int.MAX_VALUE }
        val pick = sorted.firstOrNull { it.width >= TARGET_PX } ?: sorted.last()
        return resize(pick.url)
    }

    /** Rewrites "=w120-h120-..." on googleusercontent/ggpht URLs to our size. */
    fun resize(url: String): String {
        if (!url.contains("googleusercontent.com") && !url.contains("ggpht.com")) return url
        return url.replace(Regex("""=w\d+-h\d+[^/?]*$"""), "=w$TARGET_PX-h$TARGET_PX-l90-rj")
    }
}
