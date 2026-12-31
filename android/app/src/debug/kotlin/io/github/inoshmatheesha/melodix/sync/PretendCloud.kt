package io.github.inoshmatheesha.melodix.sync

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import io.github.inoshmatheesha.melodix.core.data.sync.CloudSetup
import io.github.inoshmatheesha.melodix.core.data.sync.GoogleAccess

/**
 * Test builds: with a file "pretend-drive" in the app's files, holding the address of
 * scripts/pretend_drive.py, signing in works without Google (see android/README.md).
 */
internal fun pretendCloud(context: Context): CloudSetup? {
    val address = context.filesDir.resolve("pretend-drive").takeIf { it.exists() }?.readText()?.trim() ?: return null
    return CloudSetup(enabled = true, api = address, access = PretendAccess)
}

private object PretendAccess : GoogleAccess {
    override suspend fun signIn(ask: suspend (IntentSender) -> Intent?) = Unit
    override fun use(email: String?) = Unit
    override suspend fun token(): String = "pretend"
    override suspend fun refused(token: String) = Unit
}
