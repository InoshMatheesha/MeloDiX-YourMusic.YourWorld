package io.github.inoshmatheesha.melodix.feature.settings.update

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.data.update.AppRelease
import io.github.inoshmatheesha.melodix.core.data.update.UpdateState
import io.github.inoshmatheesha.melodix.core.ui.component.CardGroup
import io.github.inoshmatheesha.melodix.core.ui.component.IconTile
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillStyle
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.feature.settings.R
import io.github.inoshmatheesha.melodix.feature.settings.SwitchRow
import io.github.inoshmatheesha.melodix.feature.settings.formatBytes

/** The Updates page: asks GitHub for a newer Melodix, shows what's new, downloads and installs it. */
@Composable
internal fun UpdatesPage(onBack: () -> Unit, viewModel: UpdatesViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val installFailed by viewModel.installFailed.collectAsStateWithLifecycle()
    val autoCheck by viewModel.autoCheck.collectAsStateWithLifecycle()
    // The install permission is given on a system page: look again when the user comes back.
    var canInstall by remember { mutableStateOf(viewModel.canInstall()) }
    // Notifications are switched on in the system too: look again when the user comes back.
    val context = LocalContext.current
    var notify by remember { mutableStateOf(notificationsOn(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canInstall = viewModel.canInstall()
        notify = notificationsOn(context)
    }
    // The first time, Android asks; after a "no", only the system page can turn them on.
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notify = notificationsOn(context)
        if (!granted) refused = true
    }

    UpdatesScreen(
        currentVersion = viewModel.currentVersion,
        state = state,
        installFailed = installFailed,
        canInstall = canInstall,
        autoCheck = autoCheck,
        onBack = onBack,
        onCheck = viewModel::check,
        onDownload = viewModel::download,
        onCancel = viewModel::cancel,
        onAllow = viewModel::allowInstalls,
        onInstall = { viewModel.install(it.file) },
        onAutoCheck = viewModel::setAutoCheck,
        notify = notify,
        onNotify = {
            val mayAsk = Build.VERSION.SDK_INT >= 33 && !refused &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (mayAsk) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else openNotificationSettings(context)
        },
    )
}

/** True when Melodix may post notifications (the update notification among them). */
private fun notificationsOn(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

/** The system page where Melodix's notifications are switched on or off. */
private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

@Composable
internal fun UpdatesScreen(
    currentVersion: String,
    state: UpdateState,
    installFailed: Boolean,
    canInstall: Boolean,
    autoCheck: Boolean,
    onBack: () -> Unit,
    onCheck: () -> Unit,
    onDownload: (AppRelease) -> Unit,
    onCancel: () -> Unit,
    onAllow: () -> Unit,
    onInstall: (UpdateState.Ready) -> Unit,
    onAutoCheck: (Boolean) -> Unit,
    notify: Boolean = false,
    onNotify: () -> Unit = {},
) {
    val motion = MelodixTheme.motion
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_updates"),
        contentPadding = PaddingValues(top = LocalTopChromePadding.current, bottom = LocalBottomChromePadding.current + 16.dp),
    ) {
        item(key = "title") { ScreenTitle(title = stringResource(R.string.updates_title), onBack = onBack) }
        item(key = "status") {
            CardGroup {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        IconTile(icon = Icons.Rounded.SystemUpdate)
                        Text(
                            stringResource(R.string.updates_current, currentVersion),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.testTag("updates_current"),
                        )
                    }
                    // Only a change of step animates; download progress just updates in place.
                    AnimatedContent(
                        targetState = state,
                        contentKey = { it::class },
                        transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
                        label = "updateStep",
                    ) { step ->
                        StatusBody(step, installFailed, canInstall, onCheck, onDownload, onCancel, onAllow, onInstall)
                    }
                }
            }
        }
        item(key = "auto") {
            CardGroup(modifier = Modifier.padding(top = 16.dp)) {
                SwitchRow(
                    title = stringResource(R.string.updates_auto),
                    subtitle = stringResource(R.string.updates_auto_subtitle),
                    icon = Icons.Rounded.Autorenew,
                    checked = autoCheck,
                    onCheckedChange = onAutoCheck,
                    tag = "updates_auto",
                )
                // Only means something while Melodix looks by itself.
                if (autoCheck) {
                    SwitchRow(
                        title = stringResource(R.string.updates_notify),
                        subtitle = stringResource(R.string.updates_notify_subtitle),
                        icon = Icons.Rounded.Notifications,
                        checked = notify,
                        onCheckedChange = { onNotify() },
                        tag = "updates_notify",
                    )
                }
            }
        }
    }
}

/** What the card shows for each step, with the one button that moves it on. */
@Composable
private fun StatusBody(
    state: UpdateState,
    installFailed: Boolean,
    canInstall: Boolean,
    onCheck: () -> Unit,
    onDownload: (AppRelease) -> Unit,
    onCancel: () -> Unit,
    onAllow: () -> Unit,
    onInstall: (UpdateState.Ready) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        when (state) {
            UpdateState.Idle -> Button(stringResource(R.string.updates_check), "updates_check", onCheck)
            UpdateState.Checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Note(stringResource(R.string.updates_checking))
            }
            UpdateState.UpToDate -> {
                Text(
                    stringResource(R.string.updates_up_to_date),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.testTag("updates_up_to_date"),
                )
                Button(stringResource(R.string.updates_check_again), "updates_check", onCheck, PillStyle.Tonal)
            }
            is UpdateState.Available -> {
                NewVersion(state.release)
                val size = state.release.sizeBytes
                Button(
                    if (size > 0) stringResource(R.string.updates_download, formatBytes(size)) else stringResource(R.string.updates_download_plain),
                    "updates_download",
                    { onDownload(state.release) },
                )
            }
            is UpdateState.Downloading -> {
                NewVersion(state.release)
                val percent = (state.progress * 100).toInt()
                Note(
                    if (state.progress > 0f) stringResource(R.string.updates_downloading, percent)
                    else stringResource(R.string.updates_downloading_plain),
                )
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().testTag("updates_progress"),
                )
                Button(stringResource(R.string.updates_cancel), "updates_cancel", onCancel, PillStyle.Tonal)
            }
            is UpdateState.Ready -> {
                NewVersion(state.release, withNotes = false)
                when {
                    installFailed -> Note(stringResource(R.string.updates_failed_install))
                    canInstall -> Note(stringResource(R.string.updates_ready))
                    else -> Note(stringResource(R.string.updates_allow_text))
                }
                if (canInstall) {
                    Button(stringResource(R.string.updates_install), "updates_install", { onInstall(state) })
                } else {
                    Button(stringResource(R.string.updates_allow), "updates_allow", onAllow)
                }
            }
            is UpdateState.Failed -> {
                Note(
                    stringResource(
                        when (state.reason) {
                            UpdateState.Reason.Offline -> R.string.updates_failed_offline
                            UpdateState.Reason.Download -> R.string.updates_failed_download
                            UpdateState.Reason.NotOurApp -> R.string.updates_failed_not_ours
                        },
                    ),
                )
                // A stopped download starts again; anything else asks GitHub again.
                val release = state.release
                Button(
                    stringResource(R.string.updates_try_again),
                    "updates_retry",
                    { if (release != null && state.reason == UpdateState.Reason.Download) onDownload(release) else onCheck() },
                    PillStyle.Tonal,
                )
            }
        }
    }
}

/** "Melodix 3.0.0 is here" and the release notes. */
@Composable
private fun NewVersion(release: AppRelease, withNotes: Boolean = true) {
    Text(
        stringResource(R.string.updates_available, release.version),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.testTag("updates_available"),
    )
    if (withNotes && release.notes.isNotBlank()) {
        Text(
            stringResource(R.string.updates_whats_new),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(release.notes, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Button(text: String, tag: String, onClick: () -> Unit, style: PillStyle = PillStyle.Filled) {
    PillButton(text = text, onClick = onClick, style = style, modifier = Modifier.testTag(tag))
}
