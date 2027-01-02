package com.syes.mgalery.core.system

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri
import com.syes.mgalery.domain.model.GeoPoint
import java.util.Locale

/** Returns false when no activity can show the app settings. */
fun Context.openAppSettings(): Boolean = try {
    startActivity(
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        ),
    )
    true
} catch (e: ActivityNotFoundException) {
    false
}

/** Falls back to the app settings when the manage-media screen is unavailable. */
fun Context.openManageMediaSettings(): Boolean = try {
    startActivity(
        Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.fromParts("package", packageName, null)),
    )
    true
} catch (e: ActivityNotFoundException) {
    openAppSettings()
}

/** Returns false when no installed app can show a map. */
fun Context.openMap(point: GeoPoint): Boolean {
    val coordinates = String.format(Locale.ROOT, "%.6f,%.6f", point.latitude, point.longitude)
    return try {
        startActivity(Intent(Intent.ACTION_VIEW, "geo:$coordinates?q=$coordinates".toUri()))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** The screen-lock settings (spec §7: private features need one). False when unavailable. */
fun Context.openSecuritySettings(): Boolean = try {
    startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
    true
} catch (e: ActivityNotFoundException) {
    false
}
