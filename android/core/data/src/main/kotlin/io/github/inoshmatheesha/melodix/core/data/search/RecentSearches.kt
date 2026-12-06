package io.github.inoshmatheesha.melodix.core.data.search

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** The last searches, newest first, saved on the phone (never sent anywhere). */
@Singleton
class RecentSearches @Inject constructor(private val store: DataStore<Preferences>) {

    val items: Flow<List<String>> = store.data.map { decode(it[KEY]) }

    suspend fun add(query: String) {
        store.edit { it[KEY] = encode(withAdded(decode(it[KEY]), query)) }
    }

    suspend fun remove(query: String) {
        store.edit { prefs -> prefs[KEY] = encode(decode(prefs[KEY]).filterNot { it.equals(query, ignoreCase = true) }) }
    }

    suspend fun clear() {
        store.edit { it.remove(KEY) }
    }

    companion object {
        const val MAX = 20
        private val KEY = stringPreferencesKey("recent_searches")

        // A character nobody types, so searches can hold any text.
        private const val SEPARATOR = '\u001F'

        /**
         * [query] moved to the top (no duplicates, ignoring case), keeping at most [max].
         * Blank queries change nothing.
         */
        fun withAdded(list: List<String>, query: String, max: Int = MAX): List<String> {
            val clean = query.trim().replace(SEPARATOR, ' ')
            if (clean.isEmpty()) return list
            return (listOf(clean) + list.filterNot { it.equals(clean, ignoreCase = true) }).take(max)
        }

        private fun encode(list: List<String>) = list.joinToString(SEPARATOR.toString())

        private fun decode(value: String?): List<String> =
            if (value.isNullOrEmpty()) emptyList() else value.split(SEPARATOR)
    }
}
