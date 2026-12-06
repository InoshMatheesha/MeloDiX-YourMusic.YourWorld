package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.transformations
import androidx.compose.runtime.remember
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners

/** The shape of a [CoverImage]. */
enum class CoverShape { Round, Square }

/**
 * Album/track artwork. Loads with Coil (memory + disk cache, set up in the app), with
 * any black letterbox bars trimmed off ([TrimLetterbox]).
 * While loading, or when there is no artwork, shows a soft tile with a note icon.
 *
 * A cover drawn bigger than its image gets a sharper copy ([SharperCovers]).
 *
 * @param model a URL, file Uri or anything else Coil can load; null = no artwork.
 * @param cornerRadius corner radius for [CoverShape.Square].
 */
@Composable
fun CoverImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    shape: CoverShape = CoverShape.Square,
    cornerRadius: Dp = MelodixCorners.Small,
) {
    val clipShape = if (shape == CoverShape.Round) CircleShape else RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .clip(clipShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (model == null) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier
                    .fillMaxWidth(0.4f)
                    .clip(CircleShape),
            )
        } else {
            // Black letterbox bars (common on YouTube thumbnails) are cut away first, so
            // the picture fills the round or square cover instead of keeping the bars.
            val context = LocalPlatformContext.current
            val request = remember(model) {
                ImageRequest.Builder(context).data(model).transformations(TrimLetterbox).build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Default size of a cover inside a [TrackRow]. */
val TrackRowCoverSize = 48.dp
