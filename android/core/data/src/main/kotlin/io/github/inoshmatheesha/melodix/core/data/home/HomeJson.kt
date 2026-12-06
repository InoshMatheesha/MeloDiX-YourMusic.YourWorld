package io.github.inoshmatheesha.melodix.core.data.home

import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.CollectionKind
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.serialization.Serializable

/**
 * How a Home row is saved in the cache (as JSON). One shape for every row; each
 * row fills the fields it needs.
 */
@Serializable
internal data class ShelfJson(
    /** What the row was made from (the "Because you listened to" song, the day of the mixes). */
    val seed: String? = null,
    val tracks: List<TrackJson> = emptyList(),
    val albums: List<CollectionJson> = emptyList(),
    val mixes: List<MixJson> = emptyList(),
    val artists: List<String> = emptyList(),
    val imageUrl: String? = null,
)

@Serializable
internal data class TrackJson(
    val id: String,
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val durationMs: Long = 0,
    val artworkUrl: String? = null,
)

@Serializable
internal data class CollectionJson(
    val id: String,
    val kind: String,
    val title: String,
    val subtitle: String? = null,
    val artworkUrl: String? = null,
    val trackCount: Int? = null,
)

@Serializable
internal data class MixJson(val title: String, val artists: List<String>, val tracks: List<TrackJson>)

internal fun Track.toJson() = TrackJson(id, title, artists, album, durationMs, artworkUrl)
internal fun TrackJson.toTrack() = Track(id, title, artists, album, durationMs, artworkUrl)

internal fun Collection.toJson() = CollectionJson(id, kind.name, title, subtitle, artworkUrl, trackCount)
internal fun CollectionJson.toCollection() = Collection(
    id = id,
    kind = runCatching { CollectionKind.valueOf(kind) }.getOrDefault(CollectionKind.Album),
    title = title,
    subtitle = subtitle,
    artworkUrl = artworkUrl,
    trackCount = trackCount,
)
