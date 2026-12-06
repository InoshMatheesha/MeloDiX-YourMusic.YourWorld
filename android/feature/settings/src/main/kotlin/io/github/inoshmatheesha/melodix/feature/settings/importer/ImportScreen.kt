package io.github.inoshmatheesha.melodix.feature.settings.importer

import android.net.Uri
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
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import io.github.inoshmatheesha.melodix.feature.settings.GroupTitle
import java.time.LocalDate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.data.importer.ParsedExport
import io.github.inoshmatheesha.melodix.core.ui.component.CardGroup
import io.github.inoshmatheesha.melodix.core.ui.component.IconTile
import io.github.inoshmatheesha.melodix.core.ui.component.PillButton
import io.github.inoshmatheesha.melodix.core.ui.component.PillStyle
import io.github.inoshmatheesha.melodix.core.ui.component.ScreenTitle
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.feature.settings.R

/** The file types the picker offers: the export is JSON, but some file apps call it plain text or "a file". */
private val ExportTypes = arrayOf("application/json", "text/*", "application/octet-stream")

/**
 * Import & export:
 *  - add a playlist from a Spotify, YouTube Music or YouTube link;
 *  - import a Melodix file (from Melodix on a computer, or an export from this app);
 *  - export your music to such a file.
 */
@Composable
internal fun ImportPage(onBack: () -> Unit, viewModel: ImportViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val link by viewModel.link.collectAsStateWithLifecycle()
    val export by viewModel.export.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.open(uri)
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) viewModel.exportTo(uri)
    }
    ImportScreen(
        state = state,
        link = link,
        export = export,
        onBack = onBack,
        onChoose = { picker.launch(ExportTypes) },
        onImport = viewModel::import,
        onAddPlaylist = viewModel::addPlaylist,
        onAnotherPlaylist = viewModel::resetLink,
        onExport = { saver.launch("melodix-backup-${LocalDate.now()}.json") },
    )
}

@Composable
internal fun ImportScreen(
    state: ImportUiState,
    onBack: () -> Unit,
    onChoose: () -> Unit,
    onImport: () -> Unit,
    link: LinkUiState = LinkUiState.Idle,
    export: ExportUiState = ExportUiState.Idle,
    onAddPlaylist: (String) -> Unit = {},
    onAnotherPlaylist: () -> Unit = {},
    onExport: () -> Unit = {},
) {
    val motion = MelodixTheme.motion
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_import"),
        contentPadding = PaddingValues(top = LocalTopChromePadding.current, bottom = LocalBottomChromePadding.current + 16.dp),
    ) {
        item(key = "title") { ScreenTitle(title = stringResource(R.string.import_title), onBack = onBack) }
        item(key = "linkTitle") { GroupTitle(stringResource(R.string.import_group_playlists)) }
        item(key = "link") { LinkCard(link, onAddPlaylist, onAnotherPlaylist) }
        item(key = "fileTitle") { GroupTitle(stringResource(R.string.import_group_file)) }
        item(key = "card") {
            CardGroup {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        IconTile(icon = Icons.Rounded.UploadFile)
                        Text(stringResource(R.string.import_how_title), style = MaterialTheme.typography.titleMedium)
                    }
                    AnimatedContent(
                        targetState = state,
                        contentKey = { it::class },
                        transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
                        label = "importStep",
                    ) { step -> StepBody(step, onChoose, onImport, onBack) }
                }
            }
        }
        item(key = "export") {
            Column {
                Spacer(Modifier.height(12.dp))
                ExportCard(export, onExport)
            }
        }
    }
}

/** Paste a playlist link, then watch its songs being found and saved. */
@Composable
private fun LinkCard(state: LinkUiState, onAdd: (String) -> Unit, onAnother: () -> Unit) {
    val motion = MelodixTheme.motion
    CardGroup {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconTile(icon = Icons.AutoMirrored.Rounded.PlaylistAdd)
                Text(stringResource(R.string.import_link_title), style = MaterialTheme.typography.titleMedium)
            }
            AnimatedContent(
                targetState = state,
                contentKey = { it::class },
                transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
                label = "linkStep",
            ) { step ->
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    when (step) {
                        LinkUiState.Idle -> LinkField(onAdd)
                        LinkUiState.Opening -> Busy(stringResource(R.string.import_link_opening))
                        is LinkUiState.Finding -> {
                            Text(step.name, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                            LinearProgressIndicator(
                                progress = { if (step.total > 0) step.done.toFloat() / step.total else 0f },
                                modifier = Modifier.fillMaxWidth().testTag("import_link_progress"),
                            )
                            Note(stringResource(R.string.import_link_finding, step.done, step.total))
                        }
                        is LinkUiState.Done -> {
                            val r = step.result
                            Text(r.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, modifier = Modifier.testTag("import_link_done"))
                            Note(pluralStringResource(R.plurals.import_link_added, r.added, r.added))
                            if (r.notFound > 0) Note(pluralStringResource(R.plurals.import_link_not_found, r.notFound, r.notFound))
                            if (r.unreached > 0) Note(pluralStringResource(R.plurals.import_link_unreached, r.unreached, r.unreached))
                            if (r.maybeCut) Note(stringResource(R.string.import_link_cut))
                            Button(stringResource(R.string.import_link_another), "import_link_another", onAnother, PillStyle.Tonal)
                        }
                        is LinkUiState.Problem -> {
                            Note(
                                stringResource(
                                    when (step.kind) {
                                        LinkUiState.Kind.NotALink -> R.string.import_link_not_a_link
                                        LinkUiState.Kind.NotFound -> R.string.import_link_not_found_playlist
                                        LinkUiState.Kind.NoSongs -> R.string.import_link_no_songs
                                        LinkUiState.Kind.Offline -> R.string.import_link_offline
                                    },
                                ),
                            )
                            Button(stringResource(R.string.import_link_try_again), "import_link_another", onAnother)
                        }
                    }
                }
            }
        }
    }
}

/** The link field, with a paste button inside it and Add under it. */
@Composable
private fun LinkField(onAdd: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    Note(stringResource(R.string.import_link_text))
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        singleLine = true,
        shape = RoundedCornerShape(24.dp),
        placeholder = { Text(stringResource(R.string.import_link_hint)) },
        trailingIcon = {
            IconButton(onClick = { clipboard.getText()?.text?.let { text = it.trim() } }) {
                Icon(Icons.Rounded.ContentPaste, contentDescription = stringResource(R.string.import_link_paste))
            }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onAdd(text) }),
        modifier = Modifier.fillMaxWidth().testTag("import_link_field"),
    )
    PillButton(
        text = stringResource(R.string.import_link_add),
        onClick = { onAdd(text) },
        style = PillStyle.Filled,
        enabled = text.isNotBlank(),
        modifier = Modifier.testTag("import_link_add"),
    )
}

/** Save everything to a file: a backup, or to move to another phone. */
@Composable
private fun ExportCard(state: ExportUiState, onExport: () -> Unit) {
    CardGroup {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconTile(icon = Icons.Rounded.SaveAlt)
                Text(stringResource(R.string.export_title), style = MaterialTheme.typography.titleMedium)
            }
            when (state) {
                ExportUiState.Idle -> Note(stringResource(R.string.export_text))
                ExportUiState.Saving -> Busy(stringResource(R.string.export_saving))
                ExportUiState.Saved -> Note(stringResource(R.string.export_saved))
                ExportUiState.Failed -> Note(stringResource(R.string.export_failed))
            }
            if (state != ExportUiState.Saving) Button(stringResource(R.string.export_button), "export_start", onExport, PillStyle.Tonal)
        }
    }
}

@Composable
private fun StepBody(state: ImportUiState, onChoose: () -> Unit, onImport: () -> Unit, onBack: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        when (state) {
            ImportUiState.Start -> {
                Note(stringResource(R.string.import_how_text))
                Button(stringResource(R.string.import_choose), "import_choose", onChoose)
            }
            ImportUiState.Reading -> Busy(stringResource(R.string.import_reading))
            is ImportUiState.Preview -> {
                Counts(state.export)
                if (state.export.skipped > 0) Note(pluralStringResource(R.plurals.import_skipped, state.export.skipped, state.export.skipped))
                if (state.export.pending > 0) Note(pluralStringResource(R.plurals.import_pending, state.export.pending, state.export.pending))
                if (state.repeated) Note(stringResource(R.string.import_repeat))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(stringResource(R.string.import_start), "import_start", onImport)
                    Button(stringResource(R.string.import_choose_other), "import_choose", onChoose, PillStyle.Tonal)
                }
            }
            is ImportUiState.Finding -> {
                LinearProgressIndicator(
                    progress = { if (state.total > 0) state.done.toFloat() / state.total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Note(stringResource(R.string.import_link_finding, state.done, state.total))
            }
            ImportUiState.Importing -> Busy(stringResource(R.string.import_working))
            is ImportUiState.Done -> {
                val r = state.result
                Text(stringResource(R.string.import_done), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("import_done"))
                Note(stringResource(R.string.import_done_text, r.liked, r.playlistSongs, r.playlistsNew, r.history, r.statSongs))
                if (r.skipped > 0) Note(pluralStringResource(R.plurals.import_skipped, r.skipped, r.skipped))
                Button(stringResource(R.string.import_done), "import_close", onBack)
            }
            is ImportUiState.Problem -> {
                Note(
                    stringResource(
                        when (state.kind) {
                            ImportUiState.Kind.NotAnExport -> R.string.import_bad_file
                            ImportUiState.Kind.Empty -> R.string.import_empty
                            ImportUiState.Kind.CannotRead -> R.string.import_read_failed
                        },
                    ),
                )
                Button(stringResource(R.string.import_choose_other), "import_choose", onChoose)
            }
        }
    }
}

/** What the file holds: one line per kind, the number on the right. */
@Composable
private fun Counts(export: ParsedExport) {
    Text(
        stringResource(R.string.import_found),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Count(stringResource(R.string.import_liked), export.liked.size, "import_count_liked")
    Count(stringResource(R.string.import_playlists), export.playlists.size, "import_count_playlists")
    Count(stringResource(R.string.import_history), export.history.size, "import_count_history")
    Count(stringResource(R.string.import_stats), export.stats.size, "import_count_stats")
}

@Composable
private fun Count(label: String, value: Int, tag: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            value.toString(),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag(tag),
        )
    }
}

@Composable
private fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Note(text)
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
