package com.syes.mgalery.data.trash

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.syes.mgalery.data.db.MediaUri
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** A [ConsentRequest] backed by MediaStore's PendingIntent; the UI launches its IntentSender. */
class PendingIntentConsentRequest(
    override val kind: ConsentKind,
    override val mediaIds: List<Long>,
    val pendingIntent: PendingIntent,
) : ConsentRequest

/** Builds MediaStore write requests (faked in tests: Robolectric has no MediaProvider). */
fun interface ConsentRequestFactory {
    fun create(kind: ConsentKind, items: List<MediaUri>): ConsentRequest
}

/** Spec §5.4: trash / restore / delete only ever go through MediaStore's request APIs. */
class MediaStoreConsentRequestFactory @Inject constructor(
    @ApplicationContext private val context: Context,
) : ConsentRequestFactory {

    override fun create(kind: ConsentKind, items: List<MediaUri>): ConsentRequest {
        val resolver = context.contentResolver
        val uris = items.map { Uri.parse(it.uri) }
        val pendingIntent = when (kind) {
            ConsentKind.TRASH -> MediaStore.createTrashRequest(resolver, uris, true)

            ConsentKind.RESTORE -> MediaStore.createTrashRequest(resolver, uris, false)

            ConsentKind.DELETE, ConsentKind.VAULT_ORIGINALS ->
                MediaStore.createDeleteRequest(resolver, uris)
        }
        return PendingIntentConsentRequest(kind, items.map { it.id }, pendingIntent)
    }
}
