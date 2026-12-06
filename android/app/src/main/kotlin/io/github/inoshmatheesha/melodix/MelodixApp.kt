package io.github.inoshmatheesha.melodix

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import io.github.inoshmatheesha.melodix.core.ui.component.SharperCovers
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import javax.inject.Inject

/**
 * The application. Kept nearly empty on purpose: anything done here delays the first
 * frame. Services and caches start lazily when they are first needed.
 */
@HiltAndroidApp
class MelodixApp : Application(), SingletonImageLoader.Factory, Configuration.Provider {

    /**
     * WorkManager (used for downloads) is set up the first time a download starts,
     * instead of at app start. The worker finds what it needs through Hilt itself.
     */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    // Lazy: the client is only built when the first cover loads.
    @Inject lateinit var client: dagger.Lazy<OkHttpClient>

    /** Covers load over the app's shared connections, with their own memory and disk caches. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            // Coil keeps its own disk cache, so skip OkHttp's (no image stored twice).
            add(OkHttpNetworkFetcherFactory(callFactory = { client.get().newBuilder().cache(null).build() }))
            // The phone's own songs: the cover inside each file.
            add(LocalCoverFetcher.Factory(applicationContext))
            // Covers drawn bigger than their image get a sharper copy of it.
            add(SharperCovers)
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.15).build() }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("covers").toOkioPath())
                .maxSizeBytes(150L * 1024 * 1024)
                .build()
        }
        .crossfade(true)
        .build()
}
