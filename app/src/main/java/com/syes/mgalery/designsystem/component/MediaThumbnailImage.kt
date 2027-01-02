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
import com.syes.mgalery.core.image.mediaThumbnailRequest

/**
 * Square-cropped thumbnail; a broken-image icon replaces media that can't be decoded. See
 * [mediaThumbnailRequest] for how photos, videos and vault items are loaded.
 */
@Composable
fun MediaThumbnailImage(
    uri: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    memoryCacheKey: String? = null,
) {
    val context = LocalPlatformContext.current
    val model =
        remember(uri, memoryCacheKey) { mediaThumbnailRequest(context, uri, memoryCacheKey) }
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
