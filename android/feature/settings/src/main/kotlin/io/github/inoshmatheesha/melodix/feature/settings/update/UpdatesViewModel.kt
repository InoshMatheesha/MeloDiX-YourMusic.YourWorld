package io.github.inoshmatheesha.melodix.feature.settings.update

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.data.settings.SettingsRepository
import io.github.inoshmatheesha.melodix.core.data.update.AppRelease
import io.github.inoshmatheesha.melodix.core.data.update.AppUpdates
import io.github.inoshmatheesha.melodix.core.data.update.UpdateState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/** The Updates page. */
@HiltViewModel
class UpdatesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val updates: AppUpdates,
    private val settings: SettingsRepository,
) : ViewModel() {

    val state: StateFlow<UpdateState> = updates.state
    val currentVersion: String = updates.currentVersion
    val installFailed: StateFlow<Boolean> = ApkInstaller.failed

    val autoCheck: StateFlow<Boolean> = settings.settings
        .map { it.checkUpdates }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), settings.settings.value.checkUpdates)

    init {
        // Opening the page looks right away (unless it already knows the answer).
        if (state.value is UpdateState.Idle || state.value is UpdateState.Failed) updates.check()
    }

    fun check() = updates.check()
    fun download(release: AppRelease) = updates.download(release)
    fun cancel() = updates.cancel()
    fun setAutoCheck(on: Boolean) = settings.update { it.copy(checkUpdates = on) }

    fun canInstall(): Boolean = ApkInstaller.canInstall(context)
    fun allowInstalls() = ApkInstaller.openInstallPermission(context)

    fun install(file: File) {
        viewModelScope.launch { runCatching { ApkInstaller.install(context, file) }.onFailure { ApkInstaller.reportFailure() } }
    }
}
