package com.syes.mgalery.data.access

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.MediaStore
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

class AndroidMediaAccessRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) : MediaAccessRepository {

    override fun access(): MediaAccess = mediaAccessOf(
        images = granted(Manifest.permission.READ_MEDIA_IMAGES),
        videos = granted(Manifest.permission.READ_MEDIA_VIDEO),
        userSelected = granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
    )

    override fun canManageMedia(): Boolean = MediaStore.canManageMedia(context)

    private fun granted(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}

/**
 * FULL only when both images and videos are granted; PARTIAL when some media is visible (the
 * Android 14+ "Select photos" grant, or only one of the two types); NONE otherwise.
 */
internal fun mediaAccessOf(images: Boolean, videos: Boolean, userSelected: Boolean): MediaAccess =
    when {
        images && videos -> MediaAccess.FULL
        images || videos || userSelected -> MediaAccess.PARTIAL
        else -> MediaAccess.NONE
    }
