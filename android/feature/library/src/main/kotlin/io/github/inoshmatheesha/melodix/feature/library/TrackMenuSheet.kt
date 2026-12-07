package io.github.inoshmatheesha.melodix.feature.library

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.inoshmatheesha.melodix.core.data.download.Downloads
import io.github.inoshmatheesha.melodix.core.data.library.LibraryRules
import io.github.inoshmatheesha.melodix.core.data.library.LikedSongs
import io.github.inoshmatheesha.melodix.core.data.library.Playlists
import io.github.inoshmatheesha.melodix.core.model.Download
import io.github.inoshmatheesha.melodix.core.model.DownloadState
import io.github.inoshmatheesha.melodix.core.model.Playlist
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.model.isLocal
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import io.github.inoshmatheesha.melodix.core.ui.component.CoverCollage
import io.github.inoshmatheesha.melodix.core.ui.component.CoverImage
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSheet
import io.github.inoshmatheesha.melodix.core.ui.component.TrackMenuFrom
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixChrome
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the song menu does. Shared by every screen through the shell. */
@HiltViewModel
class TrackMenuViewModel @Inject constructor(
    // Lazy: the menu is part of the app frame, but these (downloads above all, which
    // need the network client) are only built when a menu first opens, not at app start.
    private val likedLazy: dagger.Lazy<LikedSongs>,
    private val playlistsLazy: dagger.Lazy<Playlists>,
    private val downloadsLazy: dagger.Lazy<Downloads>,
    private val player: PlayerConnection,
) : ViewModel() {
    private val liked get() = likedLazy.get()
    private val playlists get() = playlistsLazy.get()
    private val downloads get() = downloadsLazy.get()

    val likedIds: StateFlow<Set<String>> by lazy { liked.ids }
    val downloadStates: StateFlow<Map<String, Download>> by lazy { downloads.byTrack }
    val allPlaylists: StateFlow<List<Playlist>> by lazy {
        playlists.all.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    fun toggleLike(track: Track) = liked.toggle(track)
    fun playNext(track: Track) = player.playNext(listOf(track))
    fun addToQueue(track: Track) = player.addToQueue(listOf(track))
    fun download(track: Track) = downloads.download(track)
    fun removeDownload(track: Track) = downloads.remove(track.id)

    fun removeFromPlaylist(playlistId: Long, track: Track) {
        viewModelScope.launch { playlists.remove(playlistId, track.id) }
    }

    /** Adds [track] to [playlist]; [done] hears whether it was new there. */
    fun addToPlaylist(playlist: Playlist, track: Track, done: (Boolean) -> Unit) {
        viewModelScope.launch { done(playlists.add(playlist.id, track)) }
    }

    fun createWith(name: String, track: Track) {
        viewModelScope.launch { playlists.create(name, track) }
    }

    suspend fun playlistsWith(track: Track): Set<Long> = playlists.containing(track.id)
}

/** The song menu's two steps: the actions, or picking a playlist. */
private enum class MenuStep { Actions, Playlists }

/**
 * The song menu: a glass sheet that springs up from the bottom over everything (Now
 * Playing too), with a dimmed backdrop. Tap outside or Back closes it.
 *
 * @param request the song and where the menu was opened from; null = closed.
 */
@Composable
fun BoxScope.TrackMenuSheet(
    request: Pair<Track, TrackMenuFrom>?,
    onDismiss: () -> Unit,
    viewModel: TrackMenuViewModel = hiltViewModel(),
) {
    val motion = MelodixTheme.motion
    // Kept while the sheet slides away, so its content does not vanish first.
    var shown by remember { mutableStateOf(request) }
    if (request != null) shown = request
    var step by remember(request) { mutableStateOf(MenuStep.Actions) }
    var naming by remember { mutableStateOf(false) }
    BackHandler(enabled = request != null) { if (step == MenuStep.Playlists) step = MenuStep.Actions else onDismiss() }

    AnimatedVisibility(visible = request != null, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.5f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = stringResource(R.string.menu_close),
                    onClick = onDismiss,
                ),
        )
    }
    AnimatedVisibility(
        visible = request != null,
        modifier = Modifier.align(Alignment.BottomCenter),
        enter = slideInVertically(motion.spatial()) { it } + fadeIn(motion.effects()),
        exit = slideOutVertically(motion.spatial()) { it } + fadeOut(motion.effects()),
    ) {
        val (track, from) = shown ?: return@AnimatedVisibility
        GlassSheet(
            modifier = Modifier
                // Held sideways: not wider than a phone, and never taller than the screen.
                .widthIn(max = MenuMaxWidth)
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = MelodixChrome.SideInset, vertical = 12.dp)
                .testTag("track_menu"),
            blurBackdrop = false,
        ) {
            Grip()
            SheetHeader(track)
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val forward = targetState == MenuStep.Playlists
                    (slideInHorizontally(motion.spatial()) { if (forward) it / 3 else -it / 3 } + fadeIn(motion.effects()))
                        .togetherWith(slideOutHorizontally(motion.spatial()) { if (forward) -it / 3 else it / 3 } + fadeOut(motion.effects()))
                },
                label = "menuStep",
                // The actions scroll when the screen is short (a phone held sideways).
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            ) { current ->
                when (current) {
                    MenuStep.Actions -> ActionList(track, from, viewModel, onDismiss, onPickPlaylist = { step = MenuStep.Playlists })
                    MenuStep.Playlists -> PlaylistPicker(
                        track = track,
                        viewModel = viewModel,
                        onBack = { step = MenuStep.Actions },
                        onNew = { naming = true },
                        onDone = onDismiss,
                    )
                }
            }
        }
    }

    if (naming) {
        val track = shown?.first
        val names = viewModel.allPlaylists.collectAsStateWithLifecycle().value.map { it.name }
        val context = LocalContext.current
        NameDialog(
            title = stringResource(R.string.library_new_playlist),
            initial = LibraryRules.freeName(io.github.inoshmatheesha.melodix.core.data.library.Playlists.DEFAULT_NAME, names),
            confirm = stringResource(R.string.library_create),
            onConfirm = { name ->
                naming = false
                if (track != null) {
                    viewModel.createWith(name, track)
                    Toast.makeText(context, context.getString(R.string.menu_added_to, name), Toast.LENGTH_SHORT).show()
                }
                onDismiss()
            },
            onDismiss = { naming = false },
        )
    }
}

/** The song menu is never wider than this (a phone held sideways). */
private val MenuMaxWidth = 560.dp

@Composable
private fun Grip() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .padding(bottom = 8.dp)
                .size(width = 36.dp, height = 4.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.25f)),
        )
    }
}

@Composable
private fun SheetHeader(track: Track) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CoverImage(track.artworkUrl, null, Modifier.size(52.dp), cornerRadius = MelodixCorners.Small)
        Column(Modifier.weight(1f)) {
            Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                track.artistLine,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    androidx.compose.material3.HorizontalDivider(
        modifier = Modifier.padding(vertical = 6.dp),
        thickness = 0.5.dp,
        color = MelodixTheme.colors.hairline,
    )
}

@Composable
private fun ActionList(
    track: Track,
    from: TrackMenuFrom,
    viewModel: TrackMenuViewModel,
    onDismiss: () -> Unit,
    onPickPlaylist: () -> Unit,
) {
    val context = LocalContext.current
    val likedIds by viewModel.likedIds.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    val liked = track.id in likedIds
    val download = downloadStates[track.id]
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    Column {
        if (from != TrackMenuFrom.Player) {
            MenuRow(stringResource(R.string.menu_play_next), Icons.Rounded.QueuePlayNext, "menu_play_next") {
                viewModel.playNext(track)
                toast(context.getString(R.string.menu_queued_next))
                onDismiss()
            }
            MenuRow(stringResource(R.string.menu_add_to_queue), Icons.AutoMirrored.Rounded.QueueMusic, "menu_add_to_queue") {
                viewModel.addToQueue(track)
                toast(context.getString(R.string.menu_queued))
                onDismiss()
            }
        }
        MenuRow(
            text = stringResource(if (liked) R.string.menu_unlike else R.string.menu_like),
            icon = if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            tag = "menu_like",
        ) {
            viewModel.toggleLike(track)
            onDismiss()
        }
        MenuRow(stringResource(R.string.menu_add_to_playlist), Icons.AutoMirrored.Rounded.PlaylistAdd, "menu_add_to_playlist", onClick = onPickPlaylist)
        if (from is TrackMenuFrom.Playlist) {
            MenuRow(stringResource(R.string.menu_remove_from_playlist), Icons.Rounded.RemoveCircleOutline, "menu_remove_from_playlist") {
                viewModel.removeFromPlaylist(from.id, track)
                onDismiss()
            }
        }
        if (!track.isLocal) {
            when (download?.state) {
                DownloadState.Done -> MenuRow(stringResource(R.string.menu_remove_download), Icons.Rounded.DownloadDone, "menu_download") {
                    viewModel.removeDownload(track)
                    onDismiss()
                }
                DownloadState.Running, DownloadState.Queued -> MenuRow(
                    text = stringResource(R.string.menu_downloading),
                    icon = Icons.Rounded.Download,
                    tag = "menu_download",
                    trailing = {
                        CircularProgressIndicator(
                            progress = { download.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    },
                ) {
                    // Tapping a running download cancels it.
                    viewModel.removeDownload(track)
                    onDismiss()
                }
                else -> MenuRow(stringResource(R.string.menu_download), Icons.Rounded.Download, "menu_download") {
                    viewModel.download(track)
                    toast(context.getString(R.string.menu_download_started))
                    onDismiss()
                }
            }
        }
        shareLink(track)?.let { link ->
            MenuRow(stringResource(R.string.menu_share), Icons.Rounded.Share, "menu_share") {
                val text = "${track.title} – ${track.artistLine}\n$link"
                context.startActivity(
                    Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                onDismiss()
            }
        }
    }
}

/** A link others can open, for songs that have one (YouTube Music). */
private fun shareLink(track: Track): String? =
    if (track.id.startsWith("yt:")) "https://music.youtube.com/watch?v=" + track.id.removePrefix("yt:") else null

@Composable
private fun PlaylistPicker(
    track: Track,
    viewModel: TrackMenuViewModel,
    onBack: () -> Unit,
    onNew: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val playlists by viewModel.allPlaylists.collectAsStateWithLifecycle()
    var containing by remember(track.id) { mutableStateOf<Set<Long>>(emptySet()) }
    LaunchedEffect(track.id) { containing = viewModel.playlistsWith(track) }

    Column {
        MenuRow(stringResource(R.string.menu_back), Icons.AutoMirrored.Rounded.ArrowBack, "menu_back", onClick = onBack)
        MenuRow(stringResource(R.string.library_new_playlist), Icons.Rounded.Add, "menu_new_playlist", onClick = onNew)
        Column(
            modifier = Modifier
                .heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            playlists.forEach { playlist ->
                val inIt = playlist.id in containing
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(role = Role.Button) {
                            viewModel.addToPlaylist(playlist, track) { added ->
                                val text = if (added) R.string.menu_added_to else R.string.menu_already_in
                                Toast.makeText(context, context.getString(text, playlist.name), Toast.LENGTH_SHORT).show()
                                onDone()
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("menu_playlist"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    CoverCollage(playlist.covers, Modifier.size(40.dp), cornerRadius = MelodixCorners.Small)
                    Column(Modifier.weight(1f)) {
                        Text(playlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            pluralStringResource(R.plurals.library_songs, playlist.trackCount, playlist.trackCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (inIt) {
                        Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** One action of the menu: a monochrome icon and a label. */
@Composable
private fun MenuRow(
    text: String,
    icon: ImageVector,
    tag: String,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 14.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}
