package io.github.inoshmatheesha.melodix.core.player

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.io.IOException
import java.util.concurrent.Executors

/**
 * The notification's cover loader, with one addition: for a phone song it takes the
 * picture from inside the file (see [LocalCover]) instead of reading the whole song
 * as if it were an image. Everything else goes to [delegate].
 */
@UnstableApi
internal class LocalCoverBitmapLoader(
    private val context: Context,
    private val delegate: BitmapLoader,
) : BitmapLoader {

    private val executor = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())

    override fun supportsMimeType(mimeType: String): Boolean = delegate.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = delegate.decodeBitmap(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        if (!LocalCover.isLocalSong(uri)) return delegate.loadBitmap(uri)
        val picture = executor.submit<ByteArray?> { LocalCover.embeddedPicture(context, uri) }
        return Futures.transformAsync(
            picture,
            { bytes ->
                if (bytes == null) Futures.immediateFailedFuture(IOException("No cover in $uri")) else delegate.decodeBitmap(bytes)
            },
            MoreExecutors.directExecutor(),
        )
    }
}
