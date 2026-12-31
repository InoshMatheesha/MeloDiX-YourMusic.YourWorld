package io.github.inoshmatheesha.melodix.feature.settings

import io.github.inoshmatheesha.melodix.core.data.sync.CloudStatus
import androidx.compose.material.icons.rounded.Person
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DataSaverOn
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ImportExport
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.data.update.UpdateState
import io.github.inoshmatheesha.melodix.core.model.AppSettings
import io.github.inoshmatheesha.melodix.core.model.AudioQuality
import io.github.inoshmatheesha.melodix.core.ui.component.CardGroup
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSurface
import io.github.inoshmatheesha.melodix.core.ui.component.GroupDivider
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixLogo
import io.github.inoshmatheesha.melodix.core.ui.component.NavRow
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.component.SegmentedPills
import io.github.inoshmatheesha.melodix.core.ui.component.rememberBuildSteps
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

@Composable
internal fun SettingsRoute(
    versionName: String,
    onOpenUpdates: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenAccount: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val cacheBytes by viewModel.cacheBytes.collectAsStateWithLifecycle()
    val cleared by viewModel.cleared.collectAsStateWithLifecycle()
    val artwork by viewModel.artwork.collectAsStateWithLifecycle()
    val update by viewModel.update.collectAsStateWithLifecycle()
    val account by viewModel.account.collectAsStateWithLifecycle()
    SettingsScreen(
        versionName = versionName,
        settings = settings,
        artwork = artwork,
        onChange = viewModel::update,
        cacheBytes = cacheBytes,
        cacheCleared = cleared,
        onClearCache = viewModel::clearCache,
        newVersion = when (val u = update) {
            is UpdateState.Available -> u.release.version
            is UpdateState.Downloading -> u.release.version
            is UpdateState.Ready -> u.release.version
            else -> null
        },
        onOpenUpdates = onOpenUpdates,
        onOpenImport = onOpenImport,
        account = account,
        onOpenAccount = onOpenAccount,
    )
}

/**
 * Settings, in groups like the old app's: look and feel, Now Playing, listening,
 * storage, about. Every change is saved and takes effect at once.
 */
@Composable
internal fun SettingsScreen(
    versionName: String,
    settings: AppSettings,
    artwork: String?,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    cacheBytes: Long?,
    cacheCleared: Boolean,
    onClearCache: () -> Unit,
    newVersion: String?,
    onOpenUpdates: () -> Unit,
    onOpenImport: () -> Unit,
    account: CloudStatus = CloudStatus(),
    onOpenAccount: () -> Unit = {},
) {
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    val listState = rememberLazyListState()
    // The top of the page first, then the look, then the rest.
    val built = rememberBuildSteps(
        steps = 3,
        atOnce = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0,
    )

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_settings"),
        contentPadding = PaddingValues(top = LocalTopChromePadding.current, bottom = LocalBottomChromePadding.current + 16.dp),
    ) {
        item(key = "title") { ScreenTitle(title = stringResource(R.string.settings_title)) }
        item(key = "hero") { AppCard(versionName) }

        if (account.available) {
            item(key = "accountTitle") { GroupTitle(stringResource(R.string.account_group)) }
            item(key = "account") {
                CardGroup {
                    NavRow(
                        title = account.account?.name ?: stringResource(R.string.account_sign_in_row),
                        subtitle = account.account?.email ?: stringResource(R.string.account_sign_in_row_text),
                        icon = Icons.Rounded.Person,
                        onClick = onOpenAccount,
                        modifier = Modifier.testTag("settings_account"),
                    )
                }
            }
        }

        if (built < 2) return@LazyColumn
        item(key = "lookTitle") { GroupTitle(stringResource(R.string.settings_group_look)) }
        item(key = "look") {
            CardGroup {
                SwitchRow(
                    title = stringResource(R.string.settings_accent_cover),
                    subtitle = stringResource(R.string.settings_accent_cover_subtitle),
                    icon = Icons.Rounded.Palette,
                    checked = settings.accentFromCover,
                    onCheckedChange = { on -> onChange { it.copy(accentFromCover = on) } },
                    tag = "settings_accent_cover",
                )
                GroupDivider()
                BlockRow(
                    title = stringResource(R.string.settings_accent),
                    subtitle = stringResource(
                        if (settings.accentFromCover) R.string.settings_accent_subtitle_cover else R.string.settings_accent_subtitle,
                    ),
                    icon = Icons.Rounded.RadioButtonChecked,
                ) {
                    AccentPicker(selected = settings.accent, onSelect = { accent -> onChange { it.copy(accent = accent) } })
                }
                GroupDivider()
                SwitchRow(
                    title = stringResource(R.string.settings_motion),
                    subtitle = stringResource(R.string.settings_motion_subtitle),
                    icon = Icons.Rounded.Animation,
                    checked = settings.reduceMotion,
                    onCheckedChange = { on -> onChange { it.copy(reduceMotion = on) } },
                    tag = "settings_reduce_motion",
                )
            }
        }

        if (built < 3) return@LazyColumn
        item(key = "playerTitle") { GroupTitle(stringResource(R.string.settings_group_player)) }
        item(key = "player") {
            CardGroup {
                SwitchRow(
                    title = stringResource(R.string.settings_lyrics),
                    subtitle = stringResource(R.string.settings_lyrics_subtitle),
                    icon = Icons.Rounded.Lyrics,
                    checked = settings.showLyrics,
                    onCheckedChange = { on -> onChange { it.copy(showLyrics = on) } },
                    tag = "settings_lyrics",
                )
                GroupDivider()
                SwitchRow(
                    title = stringResource(R.string.settings_pulse),
                    subtitle = stringResource(R.string.settings_pulse_subtitle),
                    icon = Icons.Rounded.GraphicEq,
                    checked = settings.bassPulse,
                    onCheckedChange = { on -> onChange { it.copy(bassPulse = on) } },
                    tag = "settings_pulse",
                )
                AnimatedVisibility(
                    visible = settings.bassPulse,
                    enter = expandVertically(MelodixTheme.motion.spatial()) + fadeIn(),
                    exit = shrinkVertically(MelodixTheme.motion.spatial()) + fadeOut(),
                ) {
                    PulseStrengthRow(
                        strength = settings.pulseStrength,
                        artwork = artwork,
                        onChange = { new -> onChange { it.copy(pulseStrength = new) } },
                    )
                }
            }
        }

        item(key = "listenTitle") { GroupTitle(stringResource(R.string.settings_group_listening)) }
        item(key = "listen") {
            CardGroup {
                BlockRow(title = stringResource(R.string.settings_audio), icon = Icons.Rounded.Tune) {
                    val qualities = listOf(AudioQuality.High, AudioQuality.Normal, AudioQuality.DataSaver)
                    SegmentedPills(
                        options = listOf(
                            stringResource(R.string.settings_audio_high),
                            stringResource(R.string.settings_audio_normal),
                            stringResource(R.string.settings_audio_saver),
                        ),
                        selectedIndex = qualities.indexOf(settings.audioQuality).coerceAtLeast(0),
                        onSelect = { index -> onChange { it.copy(audioQuality = qualities[index]) } },
                        modifier = Modifier.testTag("settings_quality"),
                    )
                }
                GroupDivider()
                SwitchRow(
                    title = stringResource(R.string.settings_data_saver),
                    subtitle = stringResource(R.string.settings_data_saver_subtitle),
                    icon = Icons.Rounded.DataSaverOn,
                    checked = settings.dataSaver,
                    onCheckedChange = { on -> onChange { it.copy(dataSaver = on) } },
                    tag = "settings_data_saver",
                )
                GroupDivider()
                BlockRow(
                    title = stringResource(R.string.settings_crossfade),
                    subtitle = stringResource(R.string.settings_crossfade_subtitle),
                    icon = Icons.Rounded.SwapHoriz,
                    contentStart = 14.dp,
                ) {
                    CrossfadePicture(
                        seconds = settings.crossfadeSeconds,
                        onChange = { new -> onChange { it.copy(crossfadeSeconds = new) } },
                    )
                }
                GroupDivider()
                SwitchRow(
                    title = stringResource(R.string.settings_song_only),
                    subtitle = stringResource(R.string.settings_song_only_subtitle),
                    icon = Icons.Rounded.MusicNote,
                    checked = settings.songOnly,
                    onCheckedChange = { on -> onChange { it.copy(songOnly = on) } },
                    tag = "settings_song_only",
                )
            }
        }

        item(key = "storageTitle") { GroupTitle(stringResource(R.string.settings_group_storage)) }
        item(key = "storage") {
            CardGroup {
                NavRow(
                    title = stringResource(R.string.settings_cache),
                    icon = Icons.Rounded.CleaningServices,
                    subtitle = stringResource(R.string.settings_cache_subtitle),
                    trailingText = when {
                        cacheCleared && (cacheBytes ?: 0) < 1024 * 1024 -> stringResource(R.string.settings_cache_cleared)
                        cacheBytes != null -> formatBytes(cacheBytes)
                        else -> null
                    },
                    onClick = { confirmClear = true },
                    modifier = Modifier.testTag("settings_cache"),
                )
                GroupDivider()
                NavRow(
                    title = stringResource(R.string.settings_import),
                    icon = Icons.Rounded.ImportExport,
                    subtitle = stringResource(R.string.settings_import_subtitle),
                    onClick = onOpenImport,
                    modifier = Modifier.testTag("settings_import"),
                )
            }
        }

        item(key = "aboutTitle") { GroupTitle(stringResource(R.string.settings_group_about)) }
        item(key = "about") {
            CardGroup {
                NavRow(
                    title = stringResource(R.string.settings_updates),
                    icon = Icons.Rounded.SystemUpdate,
                    subtitle = stringResource(R.string.settings_updates_subtitle),
                    trailingText = newVersion?.let { stringResource(R.string.settings_update_available, it) },
                    onClick = onOpenUpdates,
                    modifier = Modifier.testTag("settings_updates"),
                )
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.settings_cache_confirm_title)) },
            text = { Text(stringResource(R.string.settings_cache_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearCache()
                }) { Text(stringResource(R.string.settings_cache_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.settings_cancel)) }
            },
        )
    }
}

/** The big card at the top: logo, name and version. */
@Composable
private fun AppCard(versionName: String) {
    val spacing = MelodixTheme.spacing
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.page, vertical = spacing.s),
        shape = RoundedCornerShape(24.dp),
        blurBackdrop = false,
    ) {
        Row(
            modifier = Modifier.padding(spacing.l),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.l),
        ) {
            MelodixLogo(size = 60.dp)
            Column {
                Text(stringResource(R.string.settings_app_name), style = MaterialTheme.typography.headlineSmall)
                Text(
                    stringResource(R.string.settings_version, versionName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("settings_version"),
                )
            }
        }
    }
}
