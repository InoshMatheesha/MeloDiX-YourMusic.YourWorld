package io.github.inoshmatheesha.melodix.feature.settings.importer

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.data.importer.ExportParser
import io.github.inoshmatheesha.melodix.core.data.importer.ImportResult
import io.github.inoshmatheesha.melodix.core.data.importer.LibraryExport
import io.github.inoshmatheesha.melodix.core.data.importer.LinkImportResult
import io.github.inoshmatheesha.melodix.core.data.importer.NotAPlaylistLinkException
import io.github.inoshmatheesha.melodix.core.data.importer.PlaylistLinkImport
import io.github.inoshmatheesha.melodix.core.sources.link.PlaylistLinkSource
import io.github.inoshmatheesha.melodix.core.sources.link.PlaylistNotFoundException
import io.github.inoshmatheesha.melodix.core.data.importer.NotAnExportException
import io.github.inoshmatheesha.melodix.core.data.importer.OldMelodixImport
import io.github.inoshmatheesha.melodix.core.data.importer.ParsedExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** The import page, step by step. */
sealed interface ImportUiState {
    data object Start : ImportUiState
    data object Reading : ImportUiState
    data class Preview(val export: ParsedExport, val repeated: Boolean) : ImportUiState
    /** Finding the songs the old app had no link for on YouTube Music: [done] of [total]. */
    data class Finding(val done: Int, val total: Int) : ImportUiState
    data object Importing : ImportUiState
    data class Done(val result: ImportResult) : ImportUiState
    data class Problem(val kind: Kind) : ImportUiState

    enum class Kind { NotAnExport, Empty, CannotRead }
}

/** "Add a playlist from a link", step by step. */
sealed interface LinkUiState {
    data object Idle : LinkUiState
    data object Opening : LinkUiState
    /** Finding the songs of [name] on YouTube Music: [done] of [total]. */
    data class Finding(val name: String, val done: Int, val total: Int) : LinkUiState
    data class Done(val result: LinkImportResult) : LinkUiState
    data class Problem(val kind: Kind) : LinkUiState

    enum class Kind { NotALink, NotFound, NoSongs, Offline }
}

/** "Export your music". */
sealed interface ExportUiState {
    data object Idle : ExportUiState
    data object Saving : ExportUiState
    data object Saved : ExportUiState
    data object Failed : ExportUiState
}

@HiltViewModel
class ImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: OldMelodixImport,
    private val links: PlaylistLinkImport,
    private val exporter: LibraryExport,
    private val songs: PlaylistLinkSource,
) : ViewModel() {

    private val _state = MutableStateFlow<ImportUiState>(ImportUiState.Start)
    val state: StateFlow<ImportUiState> = _state.asStateFlow()

    private val _link = MutableStateFlow<LinkUiState>(LinkUiState.Idle)
    val link: StateFlow<LinkUiState> = _link.asStateFlow()

    private val _export = MutableStateFlow<ExportUiState>(ExportUiState.Idle)
    val export: StateFlow<ExportUiState> = _export.asStateFlow()

    /** Reads the playlist behind a pasted link, finds its songs and saves it as a playlist. */
    fun addPlaylist(text: String) {
        if (_link.value is LinkUiState.Opening || _link.value is LinkUiState.Finding) return
        _link.value = LinkUiState.Opening
        viewModelScope.launch {
            _link.value = try {
                val playlist = links.read(text)
                if (playlist.tracks.isEmpty() && playlist.wanted.isEmpty()) {
                    LinkUiState.Problem(LinkUiState.Kind.NoSongs)
                } else {
                    val total = playlist.wanted.size.takeIf { it > 0 } ?: playlist.tracks.size
                    _link.value = LinkUiState.Finding(playlist.name, 0, total)
                    val result = links.save(playlist) { done, all -> _link.value = LinkUiState.Finding(playlist.name, done, all) }
                    if (result.added == 0) LinkUiState.Problem(LinkUiState.Kind.NoSongs) else LinkUiState.Done(result)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotAPlaylistLinkException) {
                LinkUiState.Problem(LinkUiState.Kind.NotALink)
            } catch (e: PlaylistNotFoundException) {
                LinkUiState.Problem(LinkUiState.Kind.NotFound)
            } catch (e: Exception) {
                LinkUiState.Problem(LinkUiState.Kind.Offline)
            }
        }
    }

    /** Back to the empty link field, for another playlist. */
    fun resetLink() {
        _link.value = LinkUiState.Idle
    }

    /** Writes the export into the file the user picked. */
    fun exportTo(uri: Uri) {
        _export.value = ExportUiState.Saving
        viewModelScope.launch {
            _export.value = try {
                val text = exporter.json()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.encodeToByteArray()) }
                        ?: throw java.io.IOException("No file")
                }
                ExportUiState.Saved
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ExportUiState.Failed
            }
        }
    }

    /** Reads the picked file and shows what is in it. Nothing is changed yet. */
    fun open(uri: Uri) {
        _state.value = ImportUiState.Reading
        viewModelScope.launch {
            _state.value = try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                } ?: throw java.io.IOException("No file")
                val export = withContext(Dispatchers.Default) { ExportParser.parse(text) }
                if (export.isEmpty) ImportUiState.Problem(ImportUiState.Kind.Empty)
                else ImportUiState.Preview(export, importer.wasImported(export))
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotAnExportException) {
                ImportUiState.Problem(ImportUiState.Kind.NotAnExport)
            } catch (e: Exception) {
                ImportUiState.Problem(ImportUiState.Kind.CannotRead)
            }
        }
    }

    fun import() {
        val preview = _state.value as? ImportUiState.Preview ?: return
        _state.value = ImportUiState.Importing
        viewModelScope.launch {
            _state.value = try {
                val export = if (preview.export.pending == 0) {
                    preview.export
                } else {
                    _state.value = ImportUiState.Finding(0, preview.export.pending)
                    ExportParser.resolvePending(preview.export, songs::find) { done, total ->
                        _state.value = ImportUiState.Finding(done, total)
                    }.also { _state.value = ImportUiState.Importing }
                }
                ImportUiState.Done(importer.import(export))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ImportUiState.Problem(ImportUiState.Kind.CannotRead)
            }
        }
    }
}
