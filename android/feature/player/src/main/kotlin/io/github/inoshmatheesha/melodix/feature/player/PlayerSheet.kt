package io.github.inoshmatheesha.melodix.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSheet
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.launch

/**
 * A sheet over Now Playing (Sound, Sleep timer). It closes with a tap beside it, a pull
 * down or Back.
 *
 * @param content told whether the screen is low and wide (a phone held sideways).
 */
@Composable
internal fun BoxScope.PlayerSheet(
    visible: Boolean,
    closeLabel: String,
    tag: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(wide: Boolean) -> Unit,
) {
    val motion = MelodixTheme.motion
    val screen = LocalWindowInfo.current.containerDpSize
    val wide = screen.width > screen.height && screen.height < 480.dp
    BackHandler(enabled = visible, onBack = onDismiss)

    AnimatedVisibility(visible, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.35f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = closeLabel,
                    onClick = onDismiss,
                ),
        )
    }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.BottomCenter).statusBarsPadding().navigationBarsPadding().padding(8.dp),
        enter = slideInVertically(motion.gentle()) { it + it / 8 },
        exit = slideOutVertically(motion.gentle()) { it + it / 8 },
    ) {
        val scope = rememberCoroutineScope()
        val pulled = remember { Animatable(0f) }
        val dismissAt = with(LocalDensity.current) { 90.dp.toPx() }
        GlassSheet(
            modifier = Modifier
                .widthIn(max = if (wide) 780.dp else 460.dp)
                .graphicsLayer { translationY = pulled.value }
                .draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { scope.launch { pulled.snapTo((pulled.value + it).coerceAtLeast(0f)) } },
                    onDragStopped = { speed ->
                        if (pulled.value > dismissAt || speed > 1_500f) onDismiss() else pulled.animateTo(0f, motion.spatial())
                    },
                )
                // Taps between the controls must not reach the page behind.
                .pointerInput(Unit) { detectTapGestures {} }
                .testTag(tag)
                // Nothing of the player shows through behind the controls.
                .clip(RoundedCornerShape(MelodixCorners.ExtraLarge))
                .background(MaterialTheme.colorScheme.background),
            blurBackdrop = false,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState())) { content(wide) }
        }
    }
}
