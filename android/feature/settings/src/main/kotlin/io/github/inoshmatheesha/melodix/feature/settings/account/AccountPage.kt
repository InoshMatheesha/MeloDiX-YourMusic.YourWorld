package io.github.inoshmatheesha.melodix.feature.settings.account

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.data.sync.CloudStatus
import io.github.inoshmatheesha.melodix.core.data.sync.DeviceLine
import io.github.inoshmatheesha.melodix.core.data.sync.SyncDevice
import io.github.inoshmatheesha.melodix.core.data.sync.SyncProblem
import io.github.inoshmatheesha.melodix.core.data.wrapped.WrappedStats
import io.github.inoshmatheesha.melodix.core.ui.component.CardGroup
import io.github.inoshmatheesha.melodix.core.ui.component.GroupDivider
import io.github.inoshmatheesha.melodix.core.ui.component.NavRow
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.feature.settings.GroupTitle
import io.github.inoshmatheesha.melodix.feature.settings.R
import io.github.inoshmatheesha.melodix.feature.settings.SwitchRow
import kotlinx.coroutines.delay

/** The first sync's show, then the account: devices, last sync, one listening total, and an easy way out. */
@Composable
internal fun AccountPage(onBack: () -> Unit, viewModel: AccountViewModel = hiltViewModel()) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val window = rememberGoogleWindow()
    AccountScreen(
        status = status,
        onBack = onBack,
        onGoogle = { viewModel.signIn(window) },
        onSyncNow = viewModel::syncNow,
        onWifiOnly = viewModel::setWifiOnly,
        onSignOut = viewModel::signOut,
        onDelete = viewModel::deleteSyncedData,
        onSeen = viewModel::seen,
    )
}

@Composable
internal fun AccountScreen(
    status: CloudStatus,
    onBack: () -> Unit,
    onGoogle: () -> Unit,
    onSyncNow: () -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onSignOut: () -> Unit,
    onDelete: () -> Unit,
    onSeen: () -> Unit,
) {
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    val account = status.account
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("screen_account"),
        contentPadding = PaddingValues(top = LocalTopChromePadding.current, bottom = LocalBottomChromePadding.current + 16.dp),
    ) {
        item(key = "title") { ScreenTitle(title = stringResource(R.string.account_title), onBack = onBack) }
        when {
            account != null && status.joining -> item(key = "join") { JoinShow(status.report, onDone = onSeen) }
            account == null -> item(key = "offer") {
                Column(Modifier.padding(top = MelodixTheme.spacing.s)) {
                    if (status.gone) Note(stringResource(R.string.account_gone), "account_gone")
                    SignInOffer(status, onGoogle = onGoogle, onGuest = onBack)
                }
            }
            else -> {
                item(key = "who") { Who(status) }
                status.problem?.let { problem ->
                    item(key = "problem") {
                        Column(Modifier.padding(horizontal = MelodixTheme.spacing.page, vertical = MelodixTheme.spacing.s)) {
                            Text(
                                stringResource(problemText(problem)),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("account_problem"),
                            )
                            if (problem == SyncProblem.SignInAgain || problem == SyncProblem.NotAllowed) {
                                Spacer(Modifier.height(10.dp))
                                GoogleButton(busy = status.signingIn, onClick = onGoogle)
                            }
                        }
                    }
                }
                item(key = "year") { YearCard(status.devices) }
                item(key = "devicesTitle") { GroupTitle(stringResource(R.string.account_devices)) }
                item(key = "devices") {
                    CardGroup {
                        status.devices.forEachIndexed { i, device ->
                            if (i > 0) GroupDivider()
                            NavRow(
                                title = device.name,
                                icon = if (device.kind == SyncDevice.PC) Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                trailingText = if (device.here) stringResource(R.string.account_this_device) else ago(device.lastSync),
                                modifier = Modifier.testTag("account_device"),
                            )
                        }
                    }
                }
                item(key = "syncTitle") { GroupTitle(stringResource(R.string.account_sync_group)) }
                item(key = "sync") {
                    CardGroup {
                        NavRow(
                            title = stringResource(R.string.account_sync_now),
                            subtitle = stringResource(R.string.account_sync_now_text),
                            icon = Icons.Rounded.Sync,
                            onClick = onSyncNow,
                            modifier = Modifier.testTag("account_sync_now"),
                        )
                        GroupDivider()
                        SwitchRow(
                            title = stringResource(R.string.account_wifi),
                            subtitle = stringResource(R.string.account_wifi_text),
                            icon = Icons.Rounded.Wifi,
                            checked = status.wifiOnly,
                            onCheckedChange = onWifiOnly,
                            tag = "account_wifi",
                        )
                    }
                }
                item(key = "leave") {
                    Column {
                        Spacer(Modifier.height(MelodixTheme.spacing.xl))
                        CardGroup {
                            PlainRow(stringResource(R.string.account_sign_out), MaterialTheme.colorScheme.onSurface, "account_sign_out") { asking = LEAVE }
                            androidx.compose.material3.HorizontalDivider(thickness = 0.5.dp, color = MelodixTheme.colors.hairline)
                            PlainRow(stringResource(R.string.account_delete), MaterialTheme.colorScheme.error, "account_delete") { asking = DELETE }
                        }
                    }
                }
            }
        }
    }
    asking?.let { what ->
        val delete = what == DELETE
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(if (delete) R.string.account_delete_title else R.string.account_sign_out_title)) },
            text = { Text(stringResource(if (delete) R.string.account_delete_text else R.string.account_sign_out_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = null
                        if (delete) onDelete() else onSignOut()
                    },
                    modifier = Modifier.testTag("account_confirm"),
                ) {
                    Text(
                        stringResource(if (delete) R.string.account_delete_yes else R.string.account_sign_out_yes),
                        color = if (delete) MaterialTheme.colorScheme.error else Color.Unspecified,
                    )
                }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.settings_cancel)) } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

private const val LEAVE = "leave"
private const val DELETE = "delete"

@Composable
private fun Note(text: String, tag: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = MelodixTheme.spacing.xl).padding(bottom = MelodixTheme.spacing.l).testTag(tag),
    )
}

@Composable
private fun Who(status: CloudStatus) {
    val account = status.account ?: return
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = MelodixTheme.spacing.page, vertical = MelodixTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AccountPicture(account.name, account.photo, 60.dp)
        Column(Modifier.weight(1f)) {
            Text(account.name, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("account_name"))
            Text(account.email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    status.syncing -> stringResource(R.string.account_syncing)
                    status.waitingForWifi -> stringResource(R.string.account_waiting)
                    status.lastSync == 0L -> ""
                    else -> ago(status.lastSync).let { if (it == stringResource(R.string.account_just_now)) stringResource(R.string.account_synced_now) else stringResource(R.string.account_synced, it) }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("account_state"),
            )
        }
    }
}

/** "Heard this year": one total, and how much of it each device played. */
@Composable
private fun YearCard(devices: List<DeviceLine>) {
    val heard = devices.filter { it.yearMs >= 60_000 }
    val shades = listOf(MaterialTheme.colorScheme.primary, Color(0xFFFFB59C), Color(0xFF9BE0C4), Color(0xFFFFD37A))
    CardGroup {
        Column(Modifier.padding(18.dp).testTag("account_year")) {
            Text(stringResource(R.string.account_heard), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                WrappedStats.formatListening(devices.sumOf { it.yearMs }),
                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                modifier = Modifier.testTag("account_year_total"),
            )
            if (heard.isEmpty()) return@Column
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                heard.forEachIndexed { i, d ->
                    Box(Modifier.weight(d.yearMs.toFloat()).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(shades[i % shades.size]))
                }
            }
            Spacer(Modifier.height(10.dp))
            heard.forEachIndexed { i, d ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(shades[i % shades.size]))
                    Text(d.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                    Text(WrappedStats.formatListening(d.yearMs), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                }
            }
        }
    }
}

@Composable
private fun PlainRow(text: String, color: Color, tag: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).clickable(onClick = onClick).testTag(tag).padding(horizontal = 18.dp),
        contentAlignment = Alignment.CenterStart,
    ) { Text(text, style = MaterialTheme.typography.titleMedium, color = color) }
}

/** "Just now", "5 min. ago", "Yesterday"; follows the clock while it is on screen. */
@Composable
private fun ago(at: Long): String {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(at) {
        while (true) {
            now = System.currentTimeMillis()
            delay(20_000)
        }
    }
    if (now - at < 60_000) return stringResource(R.string.account_just_now)
    return DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}
