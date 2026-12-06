package io.github.inoshmatheesha.melodix.core.sources.newpipe

import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts NewPipe Extractor the first time a source needs it (not at app start, so
 * it never slows down opening the app).
 */
@Singleton
class NewPipeSetup @Inject constructor(private val client: OkHttpClient) {

    @Volatile
    private var ready = false

    fun ensureReady() {
        if (ready) return
        synchronized(this) {
            if (ready) return
            // English text, Sri Lanka content (charts, trending, suggestions).
            NewPipe.init(OkHttpDownloader(client), Localization("en", "GB"), ContentCountry("LK"))
            ready = true
        }
    }
}
