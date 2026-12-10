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

    override fun access(): MediaAccess = when {
        granted(Manifest.permission.READ_MEDIA_IMAGES) -> MediaAccess.FULL
        granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.PARTIAL
        else -> MediaAccess.NONE
    }

    override fun canManageMedia(): Boolean = MediaStore.canManageMedia(context)

    private fun granted(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
