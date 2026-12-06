package io.github.inoshmatheesha.melodix.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixIconButton
import io.github.inoshmatheesha.melodix.core.ui.component.SearchPill
import io.github.inoshmatheesha.melodix.core.ui.component.SectionHeader
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/** Gap between the status bar and the search pill (same as the app shell's pill). */
private val PillTopGap = 8.dp

@Composable
internal fun SearchRoute(viewModel: SearchViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SearchScreen(
        state = state,
        query = viewModel.query,
        onSubmit = viewModel::submit,
        onRetry = viewModel::retry,
        onFilter = viewModel::setFilter,
        onPlayTrack = viewModel::play,
        onPlayCollection = viewModel::play,
        onRemoveRecent = viewModel::removeRecent,
        onClearRecent = viewModel::clearRecent,
    )
}

/**
 * Search. The text field sits exactly where the app's search pill is, so tapping
 * the pill looks like it comes alive. Below it, one of:
 * - recent searches (field empty),
 * - suggestions (while typing),
 * - results, grouped like the old app: chips, top artist, albums, songs, playlists.
 */
@Composable
internal fun SearchScreen(
    state: SearchUiState,
    query: TextFieldState,
    onSubmit: (String) -> Unit,
    onRetry: () -> Unit,
    onFilter: (SearchFilter) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onPlayCollection: (Collection) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearRecent: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val listState = rememberLazyListState()

    // Open the keyboard once when the screen first appears (not when coming back to results).
    var autoFocused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!autoFocused && state.submitted == null) focusRequester.requestFocus()
        autoFocused = true
    }

    // Searching puts the keyboard away, so the results get the whole screen (like the old app).
    val submit: (String) -> Unit = {
        focusManager.clearFocus()
        onSubmit(it)
    }

    // New results start at the top.
    LaunchedEffect(state.submitted) { listState.scrollToItem(0) }

    val text = query.text.toString().trim()

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_search"),
        contentPadding = PaddingValues(bottom = LocalBottomChromePadding.current + 16.dp),
    ) {
        item(key = "field", contentType = "field") {
            SearchField(query, focusRequester, onSubmit = { submit(query.text.toString()) })
        }
        when {
            text.isEmpty() -> recentSearches(state.recent, submit, onRemoveRecent, onClearRecent)
            text != state.submitted && state.suggestions.isNotEmpty() ->
                suggestions(state.suggestions, submit, onFill = { query.fill(it) })
            state.results != null -> searchResults(state, onRetry, onFilter, onPlayTrack, onPlayCollection)
        }
    }
}

@Composable
private fun SearchField(query: TextFieldState, focusRequester: FocusRequester, onSubmit: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    SearchPill(
        hint = stringResource(R.string.search_hint),
        blurBackdrop = false,
        modifier = Modifier
            .statusBarsPadding()
            .padding(top = PillTopGap),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            if (query.text.isEmpty()) {
                Text(
                    text = stringResource(R.string.search_hint),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            BasicTextField(
                state = query,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { onSubmit() },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .testTag("search_field"),
            )
        }
        if (query.text.isNotEmpty()) {
            MelodixIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.search_clear),
                onClick = {
                    query.clearText()
                    focusRequester.requestFocus()
                },
                size = 40.dp,
            )
        }
    }
}

private fun LazyListScope.recentSearches(
    recent: List<String>,
    onPick: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    item(key = "recentTitle", contentType = "header") {
        SectionHeader(
            title = stringResource(R.string.search_recent),
            icon = Icons.Rounded.History,
            actionLabel = if (recent.isNotEmpty()) stringResource(R.string.search_clear_recent) else null,
            onAction = if (recent.isNotEmpty()) onClear else null,
        )
    }
    if (recent.isEmpty()) {
        item(key = "recentEmpty", contentType = "text") {
            Text(
                text = stringResource(R.string.search_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = MelodixTheme.spacing.page),
            )
        }
    }
    items(recent, key = { "recent:$it" }, contentType = { "textRow" }) { text ->
        TextRow(
            text = text,
            icon = Icons.Rounded.History,
            onClick = { onPick(text) },
            trailingIcon = Icons.Rounded.Close,
            trailingLabel = stringResource(R.string.search_remove_recent),
            onTrailing = { onRemove(text) },
            modifier = Modifier.animateItem(),
        )
    }
}

private fun LazyListScope.suggestions(suggestions: List<String>, onPick: (String) -> Unit, onFill: (String) -> Unit) {
    items(suggestions, key = { "suggest:$it" }, contentType = { "textRow" }) { text ->
        TextRow(
            text = text,
            icon = Icons.Rounded.Search,
            onClick = { onPick(text) },
            trailingIcon = Icons.Rounded.NorthWest,
            trailingLabel = stringResource(R.string.search_use_suggestion),
            onTrailing = { onFill(text) },
            modifier = Modifier.testTag("suggestion"),
        )
    }
}

/** Puts [text] in the field (the arrow on a suggestion), so the user can keep typing. */
private fun TextFieldState.fill(text: String) {
    edit {
        replace(0, length, "$text ")
        placeCursorAtEnd()
    }
}
