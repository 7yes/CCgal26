package com.syes.mgalery.core.share

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.net.toUri
import com.syes.mgalery.R
import com.syes.mgalery.core.privacy.LocalOnLeavingApp
import kotlinx.coroutines.launch

/**
 * Every URI travels three times in one Binder transaction (EXTRA_STREAM, the target's ClipData and
 * the chooser's), so a large selection would overflow it; past this many, sharing is refused.
 */
const val MAX_SHARE_COUNT = 500

private const val TAG = "ShareImages"

enum class ShareResult { SHARED, NOTHING, TOO_MANY, FAILED }

/** The system Sharesheet for one or many pictures (spec §6.6). */
fun shareImagesIntent(uris: List<Uri>): Intent {
    require(uris.isNotEmpty()) { "Nothing to share" }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.type = "image/*"
    // ClipData carries the read grant to whichever app the user picks; typed as images, not as
    // the text/uri-list newRawUri would label it.
    send.clipData = ClipData(
        ClipDescription(null, arrayOf("image/*")),
        ClipData.Item(uris.first()),
    ).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return Intent.createChooser(send, null)
}

/** Opens the Sharesheet unless there is nothing to share or more than [MAX_SHARE_COUNT]. */
fun Context.shareImages(uris: List<String>): ShareResult {
    if (uris.isEmpty()) return ShareResult.NOTHING
    if (uris.size > MAX_SHARE_COUNT) return ShareResult.TOO_MANY
    return try {
        startActivity(shareImagesIntent(uris.map { it.toUri() }))
        ShareResult.SHARED
    } catch (e: ActivityNotFoundException) {
        ShareResult.FAILED
    } catch (e: RuntimeException) {
        // e.g. a TransactionTooLargeException (long URIs can still overflow under the cap).
        Log.w(TAG, "Couldn't open the Sharesheet", e)
        ShareResult.FAILED
    }
}

/**
 * Opens the Sharesheet for content URIs; says so in [snackbarHostState] when there are too many or
 * no app can take them. Opening it leaves the app (spec §3.4: Veil locks).
 */
@Composable
fun rememberImageSharer(snackbarHostState: SnackbarHostState): (List<String>) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val onLeaving = LocalOnLeavingApp.current
    return remember(context, resources, snackbarHostState, scope, onLeaving) {
        { uris ->
            val result = context.shareImages(uris)
            if (result == ShareResult.SHARED) onLeaving()
            val message = when (result) {
                ShareResult.SHARED, ShareResult.NOTHING -> null

                ShareResult.TOO_MANY -> resources.getQuantityString(
                    R.plurals.share_too_many,
                    MAX_SHARE_COUNT,
                    MAX_SHARE_COUNT,
                )

                ShareResult.FAILED -> resources.getString(R.string.share_no_app)
            }
            if (message != null) scope.launch { snackbarHostState.showSnackbar(message) }
        }
    }
}
