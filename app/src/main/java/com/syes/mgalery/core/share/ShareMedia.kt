package com.syes.mgalery.core.share

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.net.toUri
import com.syes.mgalery.R
import com.syes.mgalery.core.image.isVaultUri
import com.syes.mgalery.core.privacy.LocalOnLeavingApp
import com.syes.mgalery.domain.model.ShareItem
import kotlinx.coroutines.launch

/**
 * Every URI travels three times in one Binder transaction (EXTRA_STREAM, the target's ClipData and
 * the chooser's), so a large selection would overflow it; past this many, sharing is refused.
 */
const val MAX_SHARE_COUNT = 500

private const val TAG = "ShareMedia"

private const val ANY = "*/*"

enum class ShareResult { SHARED, NOTHING, TOO_MANY, FAILED }

/**
 * The intent type for [items]: their MIME type when all agree, else the family wildcard (image or
 * video) when they share one, else the full wildcard. A blank type is unknown, so only the full
 * wildcard covers it. (Kotlin comments nest, so the wildcards can't be written out here.)
 */
fun shareMimeType(items: List<ShareItem>): String {
    val types = items.mapTo(LinkedHashSet()) { it.exactMimeType() }
    return when {
        types.size == 1 -> types.single()
        types.isNotEmpty() && types.all { it.startsWith("image/") } -> "image/*"
        types.isNotEmpty() && types.all { it.startsWith("video/") } -> "video/*"
        else -> ANY
    }
}

/** The distinct MIME types of [items], in first-seen order, for the clip's description. */
fun shareMimeTypes(items: List<ShareItem>): Array<String> =
    items.mapTo(LinkedHashSet()) { it.exactMimeType() }.toTypedArray()

private fun ShareItem.exactMimeType(): String {
    val type = mimeType.trim().lowercase()
    return if ('/' in type) type else ANY
}

/** The system Sharesheet for one or many pictures and videos (spec §6.6). */
fun shareMediaIntent(items: List<ShareItem>): Intent {
    require(items.isNotEmpty()) { "Nothing to share" }
    // Defence in depth: a raw `veil-vault://` uri only Veil can open must never reach ACTION_SEND.
    // Vault items reach this function already mapped to token-granted provider uris by
    // `VaultSharing.prepare` (plan Task 19); if a caller forgets, this refuses. The message names
    // no item.
    require(items.none { isVaultUri(it.uri) }) { "Private items cannot be shared this way" }
    val uris = items.map { it.uri.toUri() }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.type = shareMimeType(items)
    // ClipData carries the read grant to whichever app the user picks; typed by what is shared,
    // not as the text/uri-list newRawUri would label it.
    send.clipData = ClipData(
        ClipDescription(null, shareMimeTypes(items)),
        ClipData.Item(uris.first()),
    ).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return Intent.createChooser(send, null)
}

/** Opens the Sharesheet unless there is nothing to share or more than [MAX_SHARE_COUNT]. */
fun Context.shareMedia(items: List<ShareItem>): ShareResult {
    if (items.isEmpty()) return ShareResult.NOTHING
    if (items.size > MAX_SHARE_COUNT) return ShareResult.TOO_MANY
    return try {
        startActivity(shareMediaIntent(items))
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
fun rememberMediaSharer(snackbarHostState: SnackbarHostState): (List<ShareItem>) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val onLeaving = LocalOnLeavingApp.current
    return remember(context, resources, snackbarHostState, scope, onLeaving) {
        { items ->
            val result = context.shareMedia(items)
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
