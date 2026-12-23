package com.syes.mgalery.core.permission

import android.Manifest
import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit

private val MEDIA_PERMISSIONS = arrayOf(
    Manifest.permission.READ_MEDIA_IMAGES,
    Manifest.permission.READ_MEDIA_VIDEO,
    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    Manifest.permission.ACCESS_MEDIA_LOCATION,
)

private const val PERMISSION_HISTORY_PREFS = "veil_permission_history"
private const val KEY_PHOTOS_ASKED = "photos_asked"

/**
 * Returns a function that shows the photo and video permission dialog. [onResult] gets
 * `permanentlyDenied = true` only when nothing was granted and Android will not show the dialog
 * again, so the UI must open app settings. A cancelled request (empty result) never calls
 * [onResult], and a first-time denial or first dismissal is never permanent. Whether Veil has ever
 * received an answer is persisted (excluded from backups), because on API 35+ a blocked request
 * still launches the permission activity, so the host pausing says nothing about a dialog being
 * shown. Callers re-read the access level themselves (it also covers "Select photos").
 */
@Composable
fun rememberMediaPermissionLauncher(onResult: (permanentlyDenied: Boolean) -> Unit): () -> Unit {
    val activity = LocalActivity.current
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) {
        context.getSharedPreferences(PERMISSION_HISTORY_PREFS, Context.MODE_PRIVATE)
    }
    val currentOnResult by rememberUpdatedState(onResult)
    val inFlight = rememberSaveable { mutableStateOf(false) }
    val rationaleBefore = rememberSaveable { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        inFlight.value = false
        if (grants.isEmpty()) return@rememberLauncherForActivityResult // cancelled
        val askedBefore = prefs.getBoolean(KEY_PHOTOS_ASKED, false)
        prefs.edit { putBoolean(KEY_PHOTOS_ASKED, true) }
        val anyGranted = grants[Manifest.permission.READ_MEDIA_IMAGES] == true ||
            grants[Manifest.permission.READ_MEDIA_VIDEO] == true ||
            grants[Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED] == true
        val rationaleAfter = activity
            ?.shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_IMAGES) ?: true
        // Android stops showing the dialog after a second denial (rationale true before, false
        // after); and once Veil has had an answer, "no rationale and nothing granted" means the
        // request is blocked. The only false positive is a user who dismissed the dialog twice
        // without ever tapping Deny: acceptable, "Open settings" still lets them grant access.
        // A first-time denial or first dismissal is never permanent.
        val permanentlyDenied = !anyGranted && !rationaleAfter &&
            (rationaleBefore.value || askedBefore)
        currentOnResult(permanentlyDenied)
    }
    return remember(launcher, activity) {
        {
            if (!inFlight.value) {
                inFlight.value = true
                rationaleBefore.value = activity
                    ?.shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_IMAGES)
                    ?: false
                launcher.launch(MEDIA_PERMISSIONS)
            }
        }
    }
}
