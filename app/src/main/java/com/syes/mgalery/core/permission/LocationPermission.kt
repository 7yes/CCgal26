package com.syes.mgalery.core.permission

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit

private const val KEY_LOCATION_ASKED = "location_asked"

/**
 * Where the system will not show the location dialog (so the UI must open Settings), as far as
 * Android lets an app tell: not granted, and either there is no activity to ask from
 * ([rationale] null), or the permission was asked before ([askedBefore]) and the rationale is not
 * on offer. "Never asked" is not blocked, so the first tap always asks; the history is persisted
 * because on API 33+ a never-asked permission and a permanently denied one look the same
 * (`shouldShowRequestPermissionRationale` is false for both).
 */
internal fun isLocationBlocked(
    granted: Boolean,
    askedBefore: Boolean,
    rationale: Boolean?,
): Boolean = !granted && (rationale == null || (askedBefore && !rationale))

/** Whether ACCESS_MEDIA_LOCATION is held, and whether the system will not ask for it again. */
data class LocationPermissionState(val granted: Boolean, val blocked: Boolean)

private fun Context.history() =
    applicationContext.getSharedPreferences(PERMISSION_HISTORY_PREFS, Context.MODE_PRIVATE)

/**
 * The permission's real state right now. The media-permissions dialog also asks for this
 * permission, so having asked for the photos counts as having asked for it.
 */
fun locationPermissionState(context: Context, activity: Activity?): LocationPermissionState {
    val granted = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val prefs = context.history()
    val asked = prefs.getBoolean(KEY_LOCATION_ASKED, false) ||
        prefs.getBoolean(KEY_PHOTOS_ASKED, false)
    val rationale = activity
        ?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_MEDIA_LOCATION)
    return LocationPermissionState(granted, isLocationBlocked(granted, asked, rationale))
}

/**
 * Returns a function that asks for ACCESS_MEDIA_LOCATION, which Veil needs to copy a photo into the
 * vault without losing its GPS data (MediaProvider hands out a stripped copy without it). [onResult]
 * gets whether it was granted and whether the system will not ask again (the UI then opens
 * Settings). Without an activity nothing can be asked: it answers "blocked" at once.
 */
@Composable
fun rememberLocationPermissionLauncher(
    onResult: (granted: Boolean, blocked: Boolean) -> Unit,
): () -> Unit {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val before = locationPermissionState(context, activity)
        // Computed from the history BEFORE this answer is recorded.
        val blocked = !granted && before.blocked
        context.history().edit { putBoolean(KEY_LOCATION_ASKED, true) }
        currentOnResult(granted, blocked)
    }
    return remember(launcher, activity) {
        {
            if (activity == null) {
                currentOnResult(false, true)
            } else {
                launcher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
            }
        }
    }
}
