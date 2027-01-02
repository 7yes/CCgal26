package com.syes.mgalery.data.sync

import android.net.Uri
import android.provider.MediaStore

/**
 * The collections whose changes matter: pictures and videos. Not `Files`, which also changes for
 * audio, documents and downloads and would trigger syncs (or end a consent wait) for nothing.
 * Register each with `notifyForDescendants = true`.
 */
fun observedMediaUris(): List<Uri> = listOf(
    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
)
