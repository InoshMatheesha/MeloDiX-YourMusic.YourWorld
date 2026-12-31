package io.github.inoshmatheesha.melodix.feature.settings.account

import android.content.Intent
import android.content.IntentSender
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.inoshmatheesha.melodix.core.data.sync.CloudSync
import javax.inject.Inject

@HiltViewModel
class AccountViewModel @Inject constructor(private val cloud: CloudSync) : ViewModel() {
    val status = cloud.status

    fun signIn(ask: suspend (IntentSender) -> Intent?) = cloud.signIn(ask)
    fun signOut() = cloud.signOut()
    fun deleteSyncedData() = cloud.deleteSyncedData()
    fun syncNow() = cloud.syncNow()
    fun setWifiOnly(on: Boolean) = cloud.setWifiOnly(on)
    fun seen() = cloud.seen()
}
