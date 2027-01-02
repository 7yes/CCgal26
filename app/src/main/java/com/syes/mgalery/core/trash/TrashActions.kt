package com.syes.mgalery.core.trash

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.usecase.trash.CompleteConsent
import com.syes.mgalery.domain.usecase.trash.RequestDeleteForever
import com.syes.mgalery.domain.usecase.trash.RequestEmptyTrash
import com.syes.mgalery.domain.usecase.trash.RequestMoveToTrash
import com.syes.mgalery.domain.usecase.trash.RequestRestore
import com.syes.mgalery.domain.usecase.trash.RequestRestoreAll
import javax.inject.Inject

/**
 * The consent round trip shared by the grid, the viewer and the bin: builds a MediaStore request
 * for the Route to launch, then finishes it with the result and says what to tell the user.
 * One instance per ViewModel (unscoped), so a rotation while the system dialog is up keeps the
 * in-flight request. A second request is refused until the first one's result is completed.
 * Main thread only.
 */
class TrashActions @Inject constructor(
    private val requestMoveToTrash: RequestMoveToTrash,
    private val requestRestore: RequestRestore,
    private val requestRestoreAll: RequestRestoreAll,
    private val requestDeleteForever: RequestDeleteForever,
    private val requestEmptyTrash: RequestEmptyTrash,
    private val completeConsent: CompleteConsent,
) {
    private var busy = false
    private var inFlight: ConsentRequest? = null

    suspend fun moveToTrash(mediaIds: Collection<Long>): ConsentRequest? =
        start { requestMoveToTrash(mediaIds) }

    suspend fun restore(mediaIds: Collection<Long>): ConsentRequest? =
        start { requestRestore(mediaIds) }

    suspend fun restoreAll(): ConsentRequest? = start { requestRestoreAll() }

    suspend fun deleteForever(mediaIds: Collection<Long>): ConsentRequest? =
        start { requestDeleteForever(mediaIds) }

    suspend fun emptyTrash(): ConsentRequest? = start { requestEmptyTrash() }

    /** Finishes the in-flight request; null when nothing was in flight. */
    suspend fun onResult(granted: Boolean): TrashMessage? {
        val request = inFlight ?: return null
        inFlight = null
        try {
            completeConsent(request, granted)
        } finally {
            // Not before: completing can wait behind a sync, and a request built meanwhile would
            // raise a second system dialog.
            busy = false
        }
        if (!granted) return TrashMessage.Cancelled
        return when (request.kind) {
            ConsentKind.TRASH -> TrashMessage.MovedToBin(request.mediaIds)

            ConsentKind.RESTORE -> TrashMessage.Restored(request.mediaIds.size)

            ConsentKind.DELETE -> TrashMessage.Deleted(request.mediaIds.size)

            // The vault's own flow (Home) completes these; never started here.
            ConsentKind.VAULT_ORIGINALS -> null
        }
    }

    private suspend fun start(build: suspend () -> ConsentRequest?): ConsentRequest? {
        if (busy) return null
        busy = true
        var request: ConsentRequest? = null
        try {
            request = build()
            inFlight = request
            return request
        } finally {
            if (request == null) busy = false
        }
    }
}
