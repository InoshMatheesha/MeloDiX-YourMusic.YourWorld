package io.github.inoshmatheesha.melodix.core.sources

import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.model.AudioStream
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.SearchResults
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.newpipe.NewPipeItems
import io.github.inoshmatheesha.melodix.core.sources.soundcloud.SoundCloudSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.AudioStream as NpAudioStream

/** Small pure parts of the sources: id mapping, source lookup and stream choice. */
class SourcePartsTest {

    private class Named(override val id: String) : MusicSource {
        override fun search(query: String): Flow<SearchResults> = emptyFlow()
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun stream(trackId: String, quality: AudioQuality): AudioStream = error("unused")
        override suspend fun related(trackId: String) = emptyList<Track>()
        override suspend fun collectionTracks(collection: Collection) = emptyList<Track>()
    }

    @Test
    fun youTubeIsTheMainSourceAndSoundCloudTheFallback() {
        val sources = MusicSources(setOf(Named("sc"), Named("yt")))
        assertEquals("yt", sources.main.id)
        assertEquals(listOf("sc"), sources.fallbacks.map { it.id })
    }

    @Test
    fun findsTheSourceThatOwnsAnId() {
        val sources = MusicSources(setOf(Named("sc"), Named("yt")))
        assertEquals("yt", sources.forItem("yt:abc").id)
        assertEquals("yt", sources.forItem("ytpl:OLAK5uy").id)
        assertEquals("sc", sources.forItem("scpl:user/sets/x").id)
    }

    @Test(expected = UnknownSourceException::class)
    fun unknownIdsFail() {
        MusicSources(setOf(Named("yt"))).forItem("local:1")
    }

    @Test
    fun soundCloudIdsKeepTheLinkPath() {
        assertEquals("sc:artist/song", SoundCloudSource.idFor("sc", "https://soundcloud.com/artist/song?in=x"))
        assertEquals("https://soundcloud.com/artist/song", SoundCloudSource.urlFor("sc:artist/song"))
        assertNull(SoundCloudSource.idFor("sc", "https://example.com/"))
    }

    @Test
    fun cleansYouTubeTopicChannelNames() {
        assertEquals("Artist", NewPipeItems.cleanArtist("Artist - Topic"))
        assertNull(NewPipeItems.cleanArtist("  "))
    }

    private fun audio(
        kbps: Int,
        format: MediaFormat = MediaFormat.M4A,
        type: AudioTrackType? = AudioTrackType.ORIGINAL,
        delivery: DeliveryMethod = DeliveryMethod.PROGRESSIVE_HTTP,
    ): NpAudioStream = NpAudioStream.Builder()
        .setId("$kbps-$format-$type")
        .setContent("https://x/$kbps/$format/$type", true)
        .setMediaFormat(format)
        .setDeliveryMethod(delivery)
        .setAverageBitrate(kbps)
        .setAudioTrackType(type)
        .build()

    @Test
    fun picksAudioByQuality() {
        val streams = listOf(audio(48, MediaFormat.WEBMA_OPUS), audio(128), audio(160, MediaFormat.WEBMA_OPUS))
        assertEquals(160, NewPipeItems.pickAudio(streams, AudioQuality.High)?.averageBitrate)
        assertEquals(128, NewPipeItems.pickAudio(streams, AudioQuality.Normal)?.averageBitrate)
        assertEquals(48, NewPipeItems.pickAudio(streams, AudioQuality.DataSaver)?.averageBitrate)
    }

    @Test
    fun neverPicksDubbedAudioOrStreamingManifests() {
        val streams = listOf(
            audio(256, type = AudioTrackType.DUBBED),
            audio(320, delivery = DeliveryMethod.DASH),
            audio(128),
        )
        assertEquals(128, NewPipeItems.pickAudio(streams, AudioQuality.High)?.averageBitrate)
    }

    @Test
    fun nothingPlayableMeansNull() {
        assertNull(NewPipeItems.pickAudio(listOf(audio(128, delivery = DeliveryMethod.HLS)), AudioQuality.High))
    }
}
