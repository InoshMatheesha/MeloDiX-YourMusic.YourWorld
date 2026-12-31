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
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import io.github.inoshmatheesha.melodix.core.data.sync.CloudStatus
import io.github.inoshmatheesha.melodix.core.data.sync.CloudSync
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The Settings page: every switch writes straight to the saved settings. */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: SettingsRepository,
    private val cache: CacheCleaner,
    updates: AppUpdates,
    cloud: CloudSync,
    player: PlayerConnection,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = repository.settings

    /** The optional account, for its row at the top. */
    val account: StateFlow<CloudStatus> = cloud.who
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), cloud.status.value.who())

    /** Shown next to Updates when a new version was found. */
    val update: StateFlow<UpdateState> = updates.state

    /** The cover of the song in the player, for the bass pulse's little preview. */
    val artwork: StateFlow<String?> = player.state
        .map { it.track?.artworkUrl }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), player.state.value.track?.artworkUrl)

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
