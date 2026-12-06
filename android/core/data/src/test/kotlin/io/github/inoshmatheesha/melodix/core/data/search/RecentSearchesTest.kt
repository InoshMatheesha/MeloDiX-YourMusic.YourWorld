package io.github.inoshmatheesha.melodix.core.data.search

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecentSearchesTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun newestFirstWithoutDuplicates() {
        val list = RecentSearches.withAdded(listOf("b", "A"), "a")
        assertEquals(listOf("a", "b"), list)
    }

    @Test
    fun keepsAtMostTheLimit() {
        val list = (1..5).fold(emptyList<String>()) { acc, i -> RecentSearches.withAdded(acc, "q$i", max = 3) }
        assertEquals(listOf("q5", "q4", "q3"), list)
    }

    @Test
    fun blankSearchesAreIgnoredAndTextIsTrimmed() {
        assertEquals(listOf("x"), RecentSearches.withAdded(listOf("x"), "   "))
        assertEquals(listOf("song", "x"), RecentSearches.withAdded(listOf("x"), "  song "))
    }

    @Test
    fun savesAddsRemovesAndClears() = runTest {
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val store = PreferenceDataStoreFactory.create(scope = scope.backgroundScope) {
            folder.newFile("test.preferences_pb").also { it.delete() }
        }
        val recent = RecentSearches(store)
        recent.add("one")
        recent.add("two, with a comma")
        assertEquals(listOf("two, with a comma", "one"), recent.items.first())
        recent.remove("ONE")
        assertEquals(listOf("two, with a comma"), recent.items.first())
        recent.clear()
        assertEquals(emptyList<String>(), recent.items.first())
    }
}
