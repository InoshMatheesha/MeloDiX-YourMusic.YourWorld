package io.github.inoshmatheesha.melodix

import android.content.Context
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.toAndroidUri
import io.github.inoshmatheesha.melodix.core.player.LocalCover
import okio.Buffer
import java.io.IOException

/** Lets Coil show the cover stored inside a phone song (see [LocalCover]). */
class LocalCoverFetcher(
    private val context: Context,
    private val uri: android.net.Uri,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        // Coil runs fetchers off the main thread.
        val bytes = LocalCover.embeddedPicture(context, uri) ?: throw IOException("No cover in $uri")
        return SourceFetchResult(
            source = ImageSource(Buffer().write(bytes), options.fileSystem),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    class Factory(private val context: Context) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val uri = data.toAndroidUri()
            return if (LocalCover.isLocalSong(uri)) LocalCoverFetcher(context, uri, options) else null
        }
    }
}
