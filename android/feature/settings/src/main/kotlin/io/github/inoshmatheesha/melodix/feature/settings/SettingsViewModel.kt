package io.github.inoshmatheesha.melodix.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.data.settings.SettingsRepository
import io.github.inoshmatheesha.melodix.core.data.storage.CacheCleaner
import io.github.inoshmatheesha.melodix.core.data.update.AppUpdates
import io.github.inoshmatheesha.melodix.core.data.update.UpdateState
import io.github.inoshmatheesha.melodix.core.model.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The Settings page: every switch writes straight to the saved settings. */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: SettingsRepository,
    private val cache: CacheCleaner,
    updates: AppUpdates,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = repository.settings

    /** Shown next to Updates when a new version was found. */
    val update: StateFlow<UpdateState> = updates.state

    fun update(change: (AppSettings) -> AppSettings) = repository.update(change)

    private val _cacheBytes = MutableStateFlow<Long?>(null)

    /** The cache's size, or null while it is being measured. */
    val cacheBytes: StateFlow<Long?> = _cacheBytes.asStateFlow()

    private val _cleared = MutableStateFlow(false)
    val cleared: StateFlow<Boolean> = _cleared.asStateFlow()

    init {
        measureCache()
    }

    fun measureCache() {
        viewModelScope.launch { _cacheBytes.value = cache.size() }
    }

    fun clearCache() {
        viewModelScope.launch {
            val images = SingletonImageLoader.get(context)
            images.memoryCache?.clear()
            images.diskCache?.clear()
            cache.clear()
            _cleared.value = true
            _cacheBytes.value = cache.size()
        }
    }
}
