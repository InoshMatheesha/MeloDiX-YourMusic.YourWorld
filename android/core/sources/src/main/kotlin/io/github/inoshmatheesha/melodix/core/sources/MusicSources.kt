package io.github.inoshmatheesha.melodix.core.sources

import javax.inject.Inject
import javax.inject.Singleton

/**
 * All music sources the app knows, and which one owns a given id.
 * The first in [ORDER] is the main source; the rest are fallbacks, in order.
 */
@Singleton
class MusicSources @Inject constructor(sources: Set<@JvmSuppressWildcards MusicSource>) {

    /** Main source first, then the fallbacks. */
    val all: List<MusicSource> = sources.sortedBy { ORDER.indexOf(it.id).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }

    val main: MusicSource get() = all.first()

    val fallbacks: List<MusicSource> get() = all.drop(1)

    /** The source that owns [itemId] ("yt:...", "scpl:..."). */
    fun forItem(itemId: String): MusicSource =
        // Longest id first, so a source called "sc" never steals "scx:" ids from a source "scx".
        all.sortedByDescending { it.id.length }.firstOrNull { it.owns(itemId) } ?: throw UnknownSourceException(itemId)

    private companion object {
        val ORDER = listOf("yt", "sc")
    }
}
