package io.github.inoshmatheesha.melodix.core.data.lyrics

import io.github.inoshmatheesha.melodix.core.data.db.LyricsDao
import io.github.inoshmatheesha.melodix.core.data.db.LyricsEntity
import io.github.inoshmatheesha.melodix.core.model.Lyrics
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lyrics for a song: from memory, then the database (so lyrics seen once, and those of
 * downloaded songs, work offline), then LRCLIB. "Not found" is remembered for a week,
 * so a song without lyrics does not ask again every time it plays.
 */
@Singleton
class LyricsRepository internal constructor(
    private val dao: LyricsDao,
    private val lrcLib: LrcLib,
    private val now: () -> Long,
) {
    @Inject
    constructor(dao: LyricsDao, client: OkHttpClient) : this(dao, LrcLib(client), System::currentTimeMillis)

    private val memory = object : LinkedHashMap<String, Lyrics>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lyrics>?) = size > MEMORY_SIZE
    }

    /** The song's lyrics. Throws IOException when they are not saved and the phone is offline. */
    suspend fun lyrics(track: Track): Lyrics {
        synchronized(memory) { memory[track.id] }?.let { return it }
        val saved = withContext(Dispatchers.IO) { dao.get(track.id) }
        val lyrics = if (saved != null && !saved.isStale()) {
            saved.toLyrics()
        } else {
            val found = lrcLib.find(track.title, track.artists.firstOrNull() ?: track.artistLine, track.durationMs)
            val entity = LyricsEntity(
                trackId = track.id,
                synced = found?.syncedLyrics?.takeIf { it.isNotBlank() },
                plain = found?.plainLyrics?.takeIf { it.isNotBlank() },
                instrumental = found?.instrumental == true,
                savedAt = now(),
            )
            withContext(Dispatchers.IO) { dao.save(entity) }
            entity.toLyrics()
        }
        synchronized(memory) { memory[track.id] = lyrics }
        return lyrics
    }

    /** Fetches and saves the lyrics now (for a download), quietly. */
    suspend fun prefetch(track: Track) {
        runCatching { lyrics(track) }
    }

    private fun LyricsEntity.isStale() = isEmpty() && now() - savedAt > NOT_FOUND_KEEP_MS

    private fun LyricsEntity.isEmpty() = synced == null && plain == null && !instrumental

    companion object {
        private const val MEMORY_SIZE = 40
        private val NOT_FOUND_KEEP_MS = TimeUnit.DAYS.toMillis(7)

        /** What a saved row means: synced lines if they parse, else plain words. */
        internal fun LyricsEntity.toLyrics(): Lyrics {
            if (instrumental && synced == null && plain == null) return Lyrics.Instrumental
            synced?.let(LrcParser::parse)?.takeIf(LrcParser::hasWords)?.let { return Lyrics.Synced(it) }
            val text = plain ?: synced?.let(::stripTimes)
            val lines = text?.lines()?.map { it.trim() }?.dropWhile { it.isEmpty() }?.dropLastWhile { it.isEmpty() }
            return if (lines.isNullOrEmpty()) {
                if (instrumental) Lyrics.Instrumental else Lyrics.None
            } else {
                Lyrics.Plain(lines)
            }
        }

        private fun stripTimes(lrc: String) = lrc.lines().joinToString("\n") { it.replace(Regex("""\[[^\]]*]"""), "").trim() }
    }
}
