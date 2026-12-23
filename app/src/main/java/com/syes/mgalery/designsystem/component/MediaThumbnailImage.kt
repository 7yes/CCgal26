package com.syes.mgalery.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.size.Size
import coil3.video.videoFrameMicros
import com.syes.mgalery.core.image.MediaThumbnail
import com.syes.mgalery.core.image.VIDEO_FRAME_MICROS
import com.syes.mgalery.core.image.VIDEO_THUMBNAIL_PX
import com.syes.mgalery.core.image.isVideoUri

/**
 * Square-cropped thumbnail; a broken-image icon replaces media that can't be decoded. Photos come
 * from MediaStore's cached thumbnails; videos (told apart by URI, see [isVideoUri]) are decoded by
 * Coil's video decoder at a frame ~1 s in.
 */
@Composable
fun MediaThumbnailImage(
    uri: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    memoryCacheKey: String? = null,
) {
    val context = LocalPlatformContext.current
    val model = remember(uri, memoryCacheKey) {
        val builder = ImageRequest.Builder(context).memoryCacheKey(memoryCacheKey)
        if (isVideoUri(uri)) {
            builder.data(uri)
                .size(Size(VIDEO_THUMBNAIL_PX, VIDEO_THUMBNAIL_PX))
                .videoFrameMicros(VIDEO_FRAME_MICROS)
        } else {
            builder.data(MediaThumbnail(uri))
        }
        builder.build()
    }
    var failed by remember(uri) { mutableStateOf(false) }
    Box(
        modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = model,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
            onSuccess = { failed = false },
            onError = { failed = true },
        )
        if (failed) {
            Icon(
                Icons.Outlined.BrokenImage,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
