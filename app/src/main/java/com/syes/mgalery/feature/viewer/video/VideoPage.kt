package com.syes.mgalery.feature.viewer.video

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.media3.common.Player
import androidx.media3.ui.compose.ContentFrame
import coil3.PlatformContext
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.size.Size
import coil3.video.videoFrameMicros
import com.syes.mgalery.core.image.VIDEO_FRAME_MICROS
import com.syes.mgalery.core.image.VIDEO_THUMBNAIL_PX
import com.syes.mgalery.core.image.thumbnailCacheKey
import com.syes.mgalery.core.image.vaultThumbnailRequest
import com.syes.mgalery.core.image.vaultThumbnailUri
import com.syes.mgalery.domain.model.MediaItem

/**
 * A video page: the grid thumbnail as a poster (so the shared-element morph lands on a picture),
 * with Media3's surface on top once [player] exists. The poster doubles as the surface's shutter,
 * so it stays until the first frame is rendered and there is no black flash. No zoom here, which
 * leaves horizontal swipes to the pager; a tap toggles the chrome like on photos.
 */
@Composable
fun VideoPage(
    media: MediaItem,
    player: Player?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    val poster = remember(media.id, media.uri) { posterRequest(context, media) }
    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        VideoPoster(poster, media.name)
        if (player != null) {
            ContentFrame(
                player = player,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                shutter = { VideoPoster(poster, null) },
            )
        }
    }
}

@Composable
private fun VideoPoster(model: ImageRequest, contentDescription: String?) {
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize(),
    )
}

/** Same request (and memory-cache key) as the grid cell, so the poster is usually instant. */
private fun posterRequest(context: PlatformContext, media: MediaItem): ImageRequest {
    // A vault video's poster is its encrypted thumbnail, never a frame decoded from the file.
    vaultThumbnailUri(media.uri)?.let {
        return vaultThumbnailRequest(context, it, thumbnailCacheKey(media.id))
    }
    return ImageRequest.Builder(context)
        .data(media.uri)
        .memoryCacheKey(thumbnailCacheKey(media.id))
        .size(Size(VIDEO_THUMBNAIL_PX, VIDEO_THUMBNAIL_PX))
        .videoFrameMicros(VIDEO_FRAME_MICROS)
        .build()
}
