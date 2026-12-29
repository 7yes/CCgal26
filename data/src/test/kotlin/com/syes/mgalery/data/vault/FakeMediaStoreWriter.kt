package com.syes.mgalery.data.vault

import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.domain.model.MediaType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * MediaStore's write side in memory. A published row shows up in [source] (what the syncer
 * reads), so the restored file is indexable; [liveRows] counts rows, pending or published.
 */
class FakeMediaStoreWriter(private val source: FakeMediaStoreSource) : MediaStoreWriter {
    class Row(
        val pending: PendingMedia,
        val spec: NewMediaSpec,
        /** The folder actually used (the original, or the fallback). */
        val path: String,
    ) {
        var bytes = ByteArray(0)
        var published = false
        var synced = false
        var mediaRow: com.syes.mgalery.data.sync.MediaRow? = null
    }

    private val rows = linkedMapOf<String, Row>()
    private var nextId = 9_000L

    /** Rejects a folder like MediaStore does for an illegal one (the writer then falls back). */
    var rejects: (String) -> Boolean = { false }

    /** Makes [insertPending] throw. */
    var failInsert = false

    /** Makes [publish] throw. */
    var failPublish = false

    /** Read-back returns these bytes instead of what was written (a faulty writer). */
    var readBackOverride: ((ByteArray) -> ByteArray)? = null

    /** Published rows stay out of [source] (the index never sees them). */
    var hidePublishedFromSource = false

    /** Makes [delete] throw (MediaStore refused). */
    var deleteFails = false

    /** Makes [sync] throw (the disk refused). */
    var failSync = false

    /** Like MediaProvider: the published row has no DATE_TAKEN (it was dropped at publish). */
    var dropsDateOnPublish = false

    /** Whether [restoreDateTaken] sticks (the real provider may ignore the update). */
    var acceptsDateUpdates = true
    val dateRequests = mutableListOf<Long>()

    /** Called before each [openOutput] buffer is accepted (per write call). */
    var onWrite: (() -> Unit)? = null

    val inserted = mutableListOf<Row>()
    val deleted = mutableListOf<String>()

    val liveRows: List<Row> get() = rows.values.toList()

    fun row(uri: String): Row? = rows[uri]

    override fun insertPending(spec: NewMediaSpec): PendingMedia {
        if (failInsert) throw IOException("insert refused")
        val fallback = if (spec.mediaType == MediaType.Video) "Movies/Veil/" else "Pictures/Veil/"
        val path = listOfNotNull(spec.relativePath, fallback).first { !rejects(it) }
        val id = nextId++
        val kind = if (spec.mediaType == MediaType.Video) "video" else "images"
        val pending = PendingMedia("content://media/$PRIMARY/$kind/media/$id", id, PRIMARY)
        val row = Row(pending, spec, path)
        rows[pending.uri] = row
        inserted += row
        return pending
    }

    override fun openOutput(pending: PendingMedia): OutputStream {
        val row = rows[pending.uri] ?: throw FileNotFoundException("no row")
        return object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                onWrite?.invoke()
                super.write(b, off, len)
            }

            override fun close() {
                row.bytes = toByteArray()
            }
        }
    }

    override fun openInput(pending: PendingMedia): InputStream {
        val row = rows[pending.uri] ?: throw FileNotFoundException("no row")
        val data = readBackOverride?.invoke(row.bytes) ?: row.bytes
        return ByteArrayInputStream(data)
    }

    override fun sync(pending: PendingMedia) {
        if (failSync) throw IOException("sync refused")
        (rows[pending.uri] ?: throw FileNotFoundException("no row")).synced = true
    }

    override fun restoreDateTaken(pending: PendingMedia, takenAtMillis: Long): DateRestore {
        dateRequests += takenAtMillis
        val row = rows[pending.uri] ?: return DateRestore.IGNORED
        val published = row.mediaRow ?: return DateRestore.IGNORED
        if (published.dateTaken == takenAtMillis) return DateRestore.NOT_NEEDED
        if (!acceptsDateUpdates) return DateRestore.IGNORED
        val updated = published.copy(dateTaken = takenAtMillis)
        row.mediaRow = updated
        if (!hidePublishedFromSource) source.add(updated)
        return DateRestore.RESTORED
    }

    /** Every uri that was published, in order (also those deleted later). */
    val publishes = mutableListOf<String>()

    override fun publish(pending: PendingMedia) {
        publishes += pending.uri
        if (failPublish) throw IOException("publish refused")
        val row = rows[pending.uri] ?: throw FileNotFoundException("no row")
        row.published = true
        val published = mediaRow(
            pending.id,
            volumeName = pending.volume,
            size = row.bytes.size.toLong(),
        )
            .copy(
                uri = pending.uri,
                name = row.spec.displayName,
                mimeType = row.spec.mimeType,
                relativePath = row.path,
                dateTaken = if (dropsDateOnPublish) null else row.spec.takenAtMillis,
                mediaType = row.spec.mediaType,
                durationMs = if (row.spec.mediaType == MediaType.Video) 4_000 else null,
            )
        row.mediaRow = published
        if (hidePublishedFromSource) return
        source.add(published)
    }

    override fun delete(uri: String) {
        if (deleteFails) throw IOException("delete refused")
        val row = rows.remove(uri) ?: return
        deleted += uri
        source.remove(row.pending.id)
    }

    override fun exists(uri: String): Boolean = uri in rows
}
