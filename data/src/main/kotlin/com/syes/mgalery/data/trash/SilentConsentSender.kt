package com.syes.mgalery.data.trash

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import com.syes.mgalery.domain.model.ConsentRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sends a consent request without any UI. Only valid with MANAGE_MEDIA: otherwise the system would
 * show its dialog over whatever app is open (M0 spike, spec §5.4).
 */
fun interface SilentConsentSender {
    /** Returns false when the system refused to send it. */
    suspend fun send(request: ConsentRequest): Boolean
}

class PendingIntentSilentSender @Inject constructor(
    @ApplicationContext private val context: Context,
) : SilentConsentSender {

    override suspend fun send(request: ConsentRequest): Boolean {
        val pendingIntent = (request as PendingIntentConsentRequest).pendingIntent
        val changed = CompletableDeferred<Unit>()
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                changed.complete(Unit)
            }
        }
        val resolver = context.contentResolver
        // Registered before sending, so the change can't slip past.
        resolver.registerContentObserver(
            // The Files collection covers images and videos, whichever the request touches.
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            true,
            observer,
        )
        return try {
            pendingIntent.send(context, 0, null, null, null, null, backgroundStartOptions())
            // MediaProvider applies the change asynchronously: wait for it so the re-read sees it.
            withTimeoutOrNull(CONFIRM_TIMEOUT_MILLIS) { changed.await() }
            true
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "The auto-empty request was cancelled", e)
            false
        } finally {
            resolver.unregisterContentObserver(observer)
        }
    }

    /** Veil is in the background here: the sender must opt in to start MediaProvider's activity. */
    private fun backgroundStartOptions(): Bundle {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
        } else {
            @Suppress("DEPRECATION")
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        }
        return ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(mode)
            .toBundle()
    }

    private companion object {
        const val TAG = "SilentConsentSender"
        const val CONFIRM_TIMEOUT_MILLIS = 10_000L
    }
}
