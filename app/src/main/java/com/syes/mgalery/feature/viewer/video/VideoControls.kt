package com.syes.mgalery.feature.viewer.video

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syes.mgalery.R

private val ScrimColor = Color.Black.copy(alpha = 0.45f)
private val CenterButtonSize = 72.dp
private val SeekLabelMinWidth = 56.dp

/** The seek row's height (above the action row); the snackbar lifts by this much while it shows. */
val VideoSeekRowHeight = 48.dp

/**
 * Our own Material 3 controls over a video page. The error state always shows; the play button and
 * the seek row follow the viewer chrome ([chromeVisible]). The seek row sits [bottomInset] above
 * the screen's bottom edge (the action row's height) so it never covers Favorite..Delete.
 */
@Composable
fun BoxScope.VideoControls(
    mediaId: Long,
    host: VideoPlayerHost,
    chromeVisible: Boolean,
    bottomInset: Dp,
) {
    val state = host.state
    if (state.hasError) {
        VideoError(onRetry = host::retry, modifier = Modifier.align(Alignment.Center))
        return
    }
    AnimatedVisibility(
        visible = chromeVisible || !state.isPlaying,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.Center),
    ) {
        CenterButton(state, onClick = { if (state.showsPause()) host.pause() else host.play() })
    }
    AnimatedVisibility(
        visible = chromeVisible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        SeekRow(mediaId, host, state, bottomInset)
    }
}

@Composable
private fun CenterButton(state: VideoPlaybackState, onClick: () -> Unit) {
    val label =
        stringResource(if (state.showsPause()) R.string.video_pause else R.string.video_play)
    Box(
        Modifier.size(CenterButtonSize).background(ScrimColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (state.isBuffering) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(CenterButtonSize - 8.dp)
                    .semantics { contentDescription = "" },
                color = Color.White,
            )
        }
        IconButton(onClick = onClick, modifier = Modifier.size(CenterButtonSize)) {
            Icon(
                if (state.showsPause()) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(40.dp),
            )
        }
    }
}

@Composable
private fun SeekRow(
    mediaId: Long,
    host: VideoPlayerHost,
    state: VideoPlaybackState,
    bottomInset: Dp,
) {
    // While the thumb is held it owns the value; the progress poll must not fight it.
    var dragFraction by remember(mediaId) { mutableStateOf<Float?>(null) }
    val fraction = dragFraction ?: seekFraction(state.positionMs, state.durationMs)
    val shownPositionMs = dragFraction?.let { positionForFraction(it, state.durationMs) }
        ?: state.positionMs
    val sliderState = remember(mediaId) { SliderState() }
    // Not while dragging: the thumb owns the value until release.
    if (dragFraction == null) sliderState.value = fraction
    val seekDescription = stringResource(R.string.video_seek)
    val muteLabel =
        stringResource(if (state.isMuted) R.string.video_unmute else R.string.video_mute)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
            .padding(bottom = bottomInset)
            .background(ScrimColor)
            // Taps on the scrim must not reach the page and toggle the chrome.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(start = 16.dp),
    ) {
        Row(
            modifier = Modifier.height(VideoSeekRowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SeekText(seekLabel(shownPositionMs))
            Slider(
                state = sliderState,
                onValueChange = {
                    sliderState.value = it
                    dragFraction = it
                },
                onValueChangeFinished = {
                    dragFraction?.let { host.seekTo(positionForFraction(it, state.durationMs)) }
                    dragFraction = null
                },
                enabled = state.durationMs > 0,
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color.White,
                    inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                ),
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = seekDescription },
            )
            SeekText(seekLabel(state.durationMs))
            IconButton(onClick = host::toggleMute) {
                Icon(
                    if (state.isMuted) {
                        Icons.AutoMirrored.Filled.VolumeOff
                    } else {
                        Icons.AutoMirrored.Filled.VolumeUp
                    },
                    contentDescription = muteLabel,
                    tint = Color.White,
                )
            }
        }
    }
}

/**
 * A seek label of fixed width: tabular digits, and room for the longest one ("0:00:00"), so the
 * slider doesn't jitter as the digits change.
 */
@Composable
private fun SeekText(text: String) {
    Text(
        text,
        color = Color.White,
        textAlign = TextAlign.End,
        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
        modifier = Modifier.widthIn(min = SeekLabelMinWidth),
    )
}

@Composable
private fun VideoError(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.Outlined.BrokenImage,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(48.dp),
        )
        Text(stringResource(R.string.video_error), color = Color.White)
        TextButton(onClick = onRetry) {
            Text(stringResource(R.string.video_retry), color = Color.White)
        }
    }
}
