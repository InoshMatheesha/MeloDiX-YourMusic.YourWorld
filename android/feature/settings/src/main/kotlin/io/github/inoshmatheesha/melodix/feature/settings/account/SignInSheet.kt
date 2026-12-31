package io.github.inoshmatheesha.melodix.feature.settings.account

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.inoshmatheesha.melodix.core.data.sync.CloudStatus
import io.github.inoshmatheesha.melodix.core.data.sync.SyncProblem
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSurface
import io.github.inoshmatheesha.melodix.core.ui.component.pressScale
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.feature.settings.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shows Google's own window and waits for its answer (null: closed). */
@Composable
internal fun rememberGoogleWindow(): suspend (IntentSender) -> Intent? {
    val waiting = remember { mutableStateOf<CompletableDeferred<Intent?>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        waiting.value?.complete(result.data.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    DisposableEffect(Unit) { onDispose { waiting.value?.complete(null) } }
    return remember(launcher) {
        { sender ->
            val answer = CompletableDeferred<Intent?>()
            withContext(Dispatchers.Main) {
                waiting.value = answer
                launcher.launch(IntentSenderRequest.Builder(sender).build())
            }
            answer.await()
        }
    }
}

/**
 * The only place that offers signing in: what syncs, what doesn't, and two buttons of
 * the same size. It opens when the user taps the circle on Home, the invite in Wrapped
 * or the row in Settings, never by itself.
 *
 * @param onSignedIn Google said yes: the first sync has started (show the account page).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignInSheet(onDismiss: () -> Unit, onSignedIn: () -> Unit, viewModel: AccountViewModel = hiltViewModel()) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val window = rememberGoogleWindow()
    LaunchedEffect(status.account != null) { if (status.account != null) onSignedIn() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        SignInOffer(
            status = status,
            onGoogle = { viewModel.signIn(window) },
            onGuest = onDismiss,
            modifier = Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding(),
        )
    }
}

@Composable
internal fun SignInOffer(status: CloudStatus, onGoogle: () -> Unit, onGuest: () -> Unit, modifier: Modifier = Modifier) {
    val spacing = MelodixTheme.spacing
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.xl)
            .padding(bottom = spacing.l)
            .testTag("sign_in_offer"),
    ) {
        Text(stringResource(R.string.account_sheet_title), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(spacing.m))
        Syncs(Icons.Rounded.Favorite, stringResource(R.string.account_sheet_likes))
        Syncs(Icons.Rounded.AutoAwesome, stringResource(R.string.account_sheet_history))
        Syncs(Icons.Rounded.DownloadForOffline, stringResource(R.string.account_sheet_downloads), quiet = true)
        Text(
            stringResource(R.string.account_sheet_where),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = spacing.s, bottom = spacing.l),
        )
        status.problem?.let {
            Text(
                stringResource(problemText(it)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = spacing.m).testTag("sign_in_problem"),
            )
        }
        GoogleButton(busy = status.signingIn || status.syncing, onClick = onGoogle)
        Spacer(Modifier.height(10.dp))
        WideButton(
            text = stringResource(R.string.account_guest),
            fill = MelodixTheme.colors.card,
            ink = MaterialTheme.colorScheme.onSurface,
            onClick = onGuest,
            modifier = Modifier.testTag("sign_in_guest"),
        )
    }
}

@Composable
private fun Syncs(icon: ImageVector, text: String, quiet: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (quiet) colors.outline else colors.primary, modifier = Modifier.size(22.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = if (quiet) colors.onSurfaceVariant else colors.onSurface)
    }
    if (!quiet) HorizontalDivider(thickness = 0.5.dp, color = MelodixTheme.colors.hairline)
}

/** Google's button, the way Google asks for it: their logo on white. */
@Composable
internal fun GoogleButton(busy: Boolean, onClick: () -> Unit) {
    WideButton(
        text = stringResource(if (busy) R.string.account_google_busy else R.string.account_google),
        fill = Color.White,
        ink = Color(0xFF1F1F1F),
        enabled = !busy,
        onClick = onClick,
        modifier = Modifier.testTag("sign_in_google"),
    ) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color(0xFF1F1F1F), strokeWidth = 2.dp)
        } else {
            Icon(painterResource(R.drawable.ic_google), contentDescription = null, tint = Color.Unspecified, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun WideButton(
    text: String,
    fill: Color,
    ink: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    lead: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .pressScale(interaction)
            .heightIn(min = 52.dp)
            .clip(CircleShape)
            .background(fill)
            .clickable(interaction, androidx.compose.material3.ripple(color = ink), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
    ) {
        lead?.invoke()
        Text(text, style = MaterialTheme.typography.titleMedium, color = ink)
    }
}

/** The user's picture, or their first letter, or (not signed in) a plain person. */
@Composable
internal fun AccountPicture(name: String?, photo: String?, size: Dp, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier.size(size).clip(CircleShape).background(if (name == null) Color.Transparent else colors.primary),
        contentAlignment = Alignment.Center,
    ) {
        if (name == null) {
            Icon(Icons.Rounded.Person, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(size * 0.5f))
        } else {
            Text(
                name.trim().take(1).uppercase(),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = MaterialTheme.typography.titleLarge.fontSize * (size / 48.dp)),
                color = colors.onPrimary,
            )
            if (photo != null) AsyncImage(photo, contentDescription = null, modifier = Modifier.size(size).clip(CircleShape))
        }
    }
}

/** The small, quiet circle at the top of Home. */
@Composable
fun AccountCircle(status: CloudStatus, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val about = status.account?.let { stringResource(R.string.account_circle_you, it.name) } ?: stringResource(R.string.account_circle_guest)
    GlassSurface(
        modifier = modifier
            .pressScale(interaction)
            .clip(CircleShape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = about }
            .testTag("account_circle"),
    ) {
        val account = status.account
        AccountPicture(account?.name, account?.photo, if (account == null) 48.dp else 38.dp, Modifier.align(Alignment.Center))
    }
}

internal fun problemText(problem: SyncProblem): Int = when (problem) {
    SyncProblem.Offline -> R.string.account_problem_offline
    SyncProblem.SignInAgain -> R.string.account_problem_sign_in
    SyncProblem.DriveFull -> R.string.account_problem_full
    SyncProblem.NewerApp -> R.string.account_problem_newer
    SyncProblem.NoPlayServices -> R.string.account_problem_play
    SyncProblem.NotAllowed -> R.string.account_problem_not_allowed
    SyncProblem.Other -> R.string.account_problem_other
}
