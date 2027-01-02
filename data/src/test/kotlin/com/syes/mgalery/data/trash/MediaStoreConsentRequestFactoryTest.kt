package com.syes.mgalery.data.trash

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.MediaUri
import com.syes.mgalery.domain.model.ConsentKind
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowContentResolver

/** Robolectric has no MediaProvider: a stand-in records which `create_*_request` call is made. */
@RunWith(RobolectricTestRunner::class)
class MediaStoreConsentRequestFactoryTest {

    private val calls = mutableListOf<String>()
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val factory = MediaStoreConsentRequestFactory(app)

    private val items = listOf(
        MediaUri(1, "content://media/external/images/media/1"),
        MediaUri(2, "content://media/external/images/media/2"),
    )

    private inner class RecordingProvider : ContentProvider() {
        override fun onCreate() = true

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            calls += method
            val intent = PendingIntent.getActivity(
                app,
                0,
                Intent("test"),
                PendingIntent.FLAG_IMMUTABLE,
            )
            return Bundle().apply { putParcelable("result", intent) }
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0
    }

    @Before
    fun setUp() {
        val provider = RecordingProvider()
        provider.attachInfo(app, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
    }

    @Test
    fun `VAULT_ORIGINALS builds a delete request`() {
        val request = factory.create(ConsentKind.VAULT_ORIGINALS, items)

        assertEquals(listOf("create_delete_request"), calls)
        assertEquals(ConsentKind.VAULT_ORIGINALS, request.kind)
        assertEquals(listOf(1L, 2L), request.mediaIds)
    }

    @Test
    fun `DELETE builds the same delete request`() {
        factory.create(ConsentKind.DELETE, items)

        assertEquals(listOf("create_delete_request"), calls)
    }

    @Test
    fun `TRASH and RESTORE build trash requests`() {
        factory.create(ConsentKind.TRASH, items)
        factory.create(ConsentKind.RESTORE, items)

        assertEquals(listOf("create_trash_request", "create_trash_request"), calls)
    }
}
