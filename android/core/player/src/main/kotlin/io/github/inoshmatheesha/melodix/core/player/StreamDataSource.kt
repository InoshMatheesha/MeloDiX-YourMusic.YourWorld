package io.github.inoshmatheesha.melodix.core.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import io.github.inoshmatheesha.melodix.core.model.OfflineAudio
import io.github.inoshmatheesha.melodix.core.model.PlaybackPrefs
import io.github.inoshmatheesha.melodix.core.sources.StreamResolver
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * The player's way of reading audio. "melodix://track/<id>" becomes:
 * - the file, for a downloaded song or one from the phone's music ([OfflineAudio]),
 * - otherwise a fresh stream link (cached while it is valid) in the quality the
 *   settings ask for, read over the app's shared OkHttp client.
 */
@UnstableApi
internal object StreamDataSource {

    fun factory(
        context: Context,
        client: OkHttpClient,
        resolver: StreamResolver,
        offline: OfflineAudio,
        prefs: PlaybackPrefs,
    ): DataSource.Factory =
        // DefaultDataSource reads files and content:// URIs itself and hands web links to OkHttp.
        ResolvingDataSource.Factory(DefaultDataSource.Factory(context, OkHttpDataSource.Factory(client))) { spec ->
            val trackId = MediaItems.trackIdOf(spec.uri) ?: return@Factory spec
            // Runs on the player's loading thread, never the main thread, so blocking is fine.
            offline.uriFor(trackId)?.let { return@Factory spec.withUri(Uri.parse(it)) }
            val stream = try {
                runBlocking { resolver.resolve(trackId, prefs.streamQuality()) }
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw StreamUnavailableException(trackId, e)
            }
            spec.buildUpon()
                .setUri(stream.url)
                .setHttpRequestHeaders(spec.httpRequestHeaders + stream.headers)
                .build()
        }
}

/** Resolving the link failed. Wrapped as an IOException so the player reports it as a load error. */
internal class StreamUnavailableException(trackId: String, cause: Throwable) :
    IOException("No stream for $trackId", cause)
