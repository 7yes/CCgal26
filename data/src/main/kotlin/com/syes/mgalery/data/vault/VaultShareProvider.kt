package com.syes.mgalery.data.vault

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.FileNotFoundException

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface VaultShareEntryPoint {
    fun endpoint(): VaultShareEndpoint
}

/**
 * Veil-only provider of the share URIs (plan §5.7): `exported=false`, `grantUriPermissions=true`.
 * Only the app that received a grant through the Sharesheet (and Veil itself) can call it, and only
 * with an unguessable, short-lived token in the path. Read only; no `insert`, `update` or `delete`.
 * The logic is in [VaultShareEndpoint].
 */
open class VaultShareProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    /** Overridden only by the instrumented test's subclass (there is no Hilt application there). */
    protected open fun endpoint(): VaultShareEndpoint? {
        val app = context?.applicationContext ?: return null
        return try {
            EntryPointAccessors.fromApplication(app, VaultShareEntryPoint::class.java).endpoint()
        } catch (_: RuntimeException) {
            null
        }
    }

    override fun getType(uri: Uri): String? = endpoint()?.type(uri)

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = endpoint()?.query(uri, projection)

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val endpoint = endpoint() ?: throw notFound()
        return endpoint.open(uri, mode)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("Read only")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int = throw UnsupportedOperationException("Read only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException("Read only")
}
