package com.syes.mgalery.data.vault

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.room.Room
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.media.MediaDetailsReader
import com.syes.mgalery.data.sync.AndroidMediaStoreSource
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.sync.SyncState
import com.syes.mgalery.data.sync.SyncStateStore
import com.syes.mgalery.data.trash.MediaStoreConsentRequestFactory
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

class InMemorySyncStateStore : SyncStateStore {
    private var state = SyncState(access = null, cursors = emptyMap())

    override suspend fun read(): SyncState = state

    override suspend fun write(state: SyncState) {
        this.state = state
    }
}

class FullAccess : MediaAccessRepository {
    override fun access(): MediaAccess = MediaAccess.FULL

    override fun canManageMedia(): Boolean = false
}

class RecordingScheduler : VaultMoveScheduler {
    override fun schedule() = Unit

    override suspend fun scheduleIfPending() = Unit
}

/** An Error, not an Exception: the mover turns every Exception of a step into a failed attempt. */
class CrashAt(message: String) : Error(message)

private val MEDIA_PERMISSIONS = listOf(
    android.Manifest.permission.READ_MEDIA_IMAGES,
    android.Manifest.permission.READ_MEDIA_VIDEO,
    android.Manifest.permission.ACCESS_MEDIA_LOCATION,
)

/**
 * The real object graph (Keystore, filesystem, MediaStore, Room, decoders) built by hand. Every
 * MediaStore row whose display name starts with [prefix] and every new vault file is removed by
 * [cleanUp], whatever the test did.
 */
class RealStackRig(val context: Context, private val databaseName: String? = null) {
    val runId: String = java.lang.Long.toString(System.nanoTime(), 36)
    val prefix = "veil_it_${runId}_"
    val resolver = context.contentResolver

    /** In memory, or a real file database (WAL, `-shm`) named [databaseName], deleted by [cleanUp]. */
    val db: VeilDatabase = if (databaseName == null) {
        Room.inMemoryDatabaseBuilder(context, VeilDatabase::class.java).build()
    } else {
        VeilDatabase.builder(context, databaseName).build()
    }
    val keys = AndroidKeystoreVaultKeyProvider(context)
    val cipher = VaultCipher(keys)
    val storage = VaultStorage(context)
    val writer = AndroidMediaStoreWriter(context)

    /**
     * Revoking a runtime permission through UiAutomation kills the (instrumented) process, so
     * "permission revoked" is simulated by a context that answers DENIED for ACCESS_MEDIA_LOCATION
     * while [locationDenied] is set. The reader, the resolver and MediaStore stay real.
     */
    @Volatile
    var locationDenied = false

    private val readerContext = object : android.content.ContextWrapper(context) {
        override fun checkSelfPermission(permission: String): Int =
            if (locationDenied && permission == android.Manifest.permission.ACCESS_MEDIA_LOCATION) {
                android.content.pm.PackageManager.PERMISSION_DENIED
            } else {
                super.checkSelfPermission(permission)
            }
    }

    val reader = AndroidOriginalReader(readerContext)
    val thumbnails = AndroidThumbnailMaker(context)
    val details = AndroidOriginalDetails(MediaDetailsReader(context))
    val syncer = MediaSyncer(
        AndroidMediaStoreSource(context),
        db.mediaDao(),
        InMemorySyncStateStore(),
        FullAccess(),
        db.trashDao(),
    )
    val originals = VaultOriginals(
        db.vaultDao(),
        db.mediaDao(),
        syncer,
        MediaStoreConsentRequestFactory(context),
    )
    val repo = RoomVaultRepository(db.vaultDao(), storage, RecordingScheduler(), originals)

    var inHook: ((MoveStep) -> Unit)? = null
    var outHook: ((MoveOutStep) -> Unit)? = null

    val vaultRoot = File(context.noBackupFilesDir, "vault")
    private val filesBefore = vaultFiles()

    init {
        grantMediaPermissions()
    }

    private val automation
        get() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .uiAutomation

    /** The real permission path: the test APK declares and is granted these at run time. */
    fun grantMediaPermissions() {
        MEDIA_PERMISSIONS.forEach { automation.grantRuntimePermission(context.packageName, it) }
    }

    /** A mover over the same database and storage: a "restarted process" when built again. */
    fun newMover() = VaultMover(
        db.vaultDao(),
        db.mediaDao(),
        keys,
        cipher,
        storage,
        reader,
        thumbnails,
        details,
        { step -> inHook?.invoke(step) },
        writer,
        syncer,
        AndroidExternalSpace(),
        { step -> outHook?.invoke(step) },
    )

    private fun vaultFiles(): Set<File> = listOf("items", "thumbs", "tmp").flatMap {
        File(vaultRoot, it).listFiles().orEmpty().toList()
    }.toSet()

    fun vaultFilesCreated(): List<File> = (vaultFiles() - filesBefore).toList()

    /** Inserts a published image as this app; [write] streams the bytes. Returns its uri. */
    fun insert(
        name: String,
        mime: String = "image/jpeg",
        relativePath: String = "Pictures/VeilIt/",
        write: (java.io.OutputStream) -> Unit,
    ): Uri {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values))
        resolver.openOutputStream(uri, "w")!!.use(write)
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        check(resolver.update(uri, done, null, null) == 1)
        return uri
    }

    fun insert(name: String, bytes: ByteArray, mime: String = "image/jpeg"): Uri =
        insert(name, mime) { it.write(bytes) }

    /** Rows (pending and trashed included) of the images collection whose name starts like [namePrefix]. */
    fun rows(namePrefix: String = prefix): List<Row> {
        val extras = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putString(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            )
            putStringArray(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf("$namePrefix%"),
            )
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val result = ArrayList<Row>()
        resolver.query(collection, ROW_PROJECTION, extras, null)?.use {
            while (it.moveToNext()) {
                result += Row(
                    id = it.getLong(0),
                    name = it.getString(1),
                    mime = it.getString(2),
                    dateTaken = if (it.isNull(3)) null else it.getLong(3),
                    relativePath = it.getString(4),
                    pending = it.getInt(5),
                    size = it.getLong(6),
                )
            }
        }
        return result
    }

    fun row(uri: Uri): Row? = rows().firstOrNull { it.id == ContentUris.parseId(uri) }

    /** A small real JPEG without EXIF. */
    fun plainJpeg(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(
            64,
            48,
            android.graphics.Bitmap.Config.ARGB_8888,
        )
        bitmap.eraseColor(0xFF336699.toInt())
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        input.use {
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Of(uri: Uri): String = sha256(resolver.openInputStream(uri)!!)

    fun contentUri(id: Long): Uri = ContentUris.withAppendedId(
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        id,
    )

    /** Deletes every row and vault file this test created; safe to call after any failure. */
    fun cleanUp() {
        runCatching { db.close() }
        databaseName?.let { runCatching { context.deleteDatabase(it) } }
        for (row in rows()) runCatching { resolver.delete(contentUri(row.id), null, null) }
        vaultFilesCreated().forEach { it.delete() }
    }

    data class Row(
        val id: Long,
        val name: String,
        val mime: String?,
        val dateTaken: Long?,
        val relativePath: String?,
        val pending: Int,
        val size: Long,
    )

    private companion object {
        val ROW_PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.SIZE,
        )
    }
}
