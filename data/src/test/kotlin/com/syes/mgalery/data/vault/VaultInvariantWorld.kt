package com.syes.mgalery.data.vault

import android.content.Context
import android.database.Cursor
import androidx.paging.PagingSource
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.crypto.tink.Aead
import com.google.crypto.tink.StreamingAead
import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MediaWithFavorite
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.db.mediaFingerprint
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.data.testing.videoRow
import com.syes.mgalery.data.trash.ConsentRequestFactory
import com.syes.mgalery.data.trash.SilentConsentSender
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.model.VaultDeleteOutcome
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Random
import java.util.SortedSet
import java.util.TreeSet
import java.util.concurrent.CancellationException

/** An invariant of the vault failed; the message carries the seed and the operation log. */
class InvariantViolation(message: String) : AssertionError(message)

/** A simulated process death that is not tied to a probe step (cipher, writer). */
class ChaosCrash(label: String) : Error("crash: $label")

/**
 * One-shot failure injection. `*Io` throws an [IOException] (ENOSPC) the mover handles as a clean
 * failure; `*Crash` throws a [RuntimeException] the mover lets escape, like a process death.
 */
class Faults {
    var probe: MoveStep? = null
    var outProbe: MoveOutStep? = null

    /** A CancellationException (the worker was stopped) at that step, not a crash. */
    var cancelProbe: MoveStep? = null
    var cancelOutProbe: MoveOutStep? = null
    var encryptIoAfter: Int? = null
    var encryptCrashAfter: Int? = null
    var writerIoAfter: Int? = null
    var writerCrashAfter: Int? = null
    var failInsertOnce = false
    var failPublishOnce = false

    fun disarm() {
        probe = null
        outProbe = null
        cancelProbe = null
        cancelOutProbe = null
        encryptIoAfter = null
        encryptCrashAfter = null
        writerIoAfter = null
        writerCrashAfter = null
        failInsertOnce = false
        failPublishOnce = false
    }

    fun describe(): String = listOfNotNull(
        probe?.let { "probe=$it" },
        outProbe?.let { "outProbe=$it" },
        cancelProbe?.let { "cancelProbe=$it" },
        cancelOutProbe?.let { "cancelOutProbe=$it" },
        encryptIoAfter?.let { "encryptIo@$it" },
        encryptCrashAfter?.let { "encryptCrash@$it" },
        writerIoAfter?.let { "writerIo@$it" },
        writerCrashAfter?.let { "writerCrash@$it" },
        "insertFails".takeIf { failInsertOnce },
        "publishFails".takeIf { failPublishOnce },
    ).joinToString().ifEmpty { "none" }
}

/** Passes [limit] bytes through, then fails once (consuming the fault) and keeps failing. */
private class FaultyOutput(
    out: OutputStream,
    private val limit: Int,
    private val crash: Boolean,
    private val consume: () -> Unit,
) : FilterOutputStream(out) {
    private var written = 0

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        val room = limit - written
        if (len > room) {
            if (room > 0) {
                out.write(b, off, room)
                written += room
            }
            consume()
            throw if (crash) {
                ChaosCrash("write after $limit bytes")
            } else {
                IOException("No space left on device")
            }
        }
        out.write(b, off, len)
        written += len
    }
}

private class ChaosStreamingAead(private val inner: StreamingAead, private val faults: Faults) :
    StreamingAead by inner {
    override fun newEncryptingStream(
        ciphertextDestination: OutputStream,
        associatedData: ByteArray,
    ): OutputStream {
        val real = inner.newEncryptingStream(ciphertextDestination, associatedData)
        faults.encryptCrashAfter?.let {
            return FaultyOutput(real, it, crash = true) { faults.encryptCrashAfter = null }
        }
        faults.encryptIoAfter?.let {
            return FaultyOutput(real, it, crash = false) { faults.encryptIoAfter = null }
        }
        return real
    }
}

/** Real keys behind [Faults] (failures inside the encrypting stream) and a "keystore down" switch. */
class ChaosKeys(private val delegate: InMemoryVaultKeyProvider, private val faults: Faults) :
    VaultKeyProvider {
    var down = false

    override fun streamingAead(): StreamingAead {
        if (down) throw VaultKeyException("Keystore unavailable")
        return ChaosStreamingAead(delegate.streamingAead(), faults)
    }

    override fun aead(): Aead {
        if (down) throw VaultKeyException("Keystore unavailable")
        return delegate.aead()
    }

    override fun requireExistingKeys() {
        if (down) throw VaultKeyException("Keystore unavailable")
        delegate.requireExistingKeys()
    }
}

/** [FakeMediaStoreWriter] behind [Faults]: failures from the output stream, insert and publish. */
class ChaosWriter(val inner: FakeMediaStoreWriter, private val faults: Faults) :
    MediaStoreWriter by inner {
    override fun insertPending(spec: NewMediaSpec): PendingMedia {
        if (faults.failInsertOnce) {
            faults.failInsertOnce = false
            throw IOException("insert refused")
        }
        return inner.insertPending(spec)
    }

    override fun publish(pending: PendingMedia) {
        if (faults.failPublishOnce) {
            faults.failPublishOnce = false
            throw IOException("publish refused")
        }
        inner.publish(pending)
    }

    override fun openOutput(pending: PendingMedia): OutputStream {
        val real = inner.openOutput(pending)
        faults.writerCrashAfter?.let {
            return FaultyOutput(real, it, crash = true) { faults.writerCrashAfter = null }
        }
        faults.writerIoAfter?.let {
            return FaultyOutput(real, it, crash = false) { faults.writerIoAfter = null }
        }
        return real
    }
}

/** The model's picture: what MediaStore holds and what the user did to it. */
class Photo(val id: Long, val isVideo: Boolean, initial: ByteArray) {
    var bytes: ByteArray? = initial
        private set
    var lastHash: String = hex(sha(initial))
        private set

    /** Logical tags (regular and private) of the photo's live row. */
    val tags: SortedSet<Long> = TreeSet()
    var fav = false

    /** Content that must stay recoverable; null once another app took the original away. */
    var protectedHash: String? = null

    /** Content hash of the encrypted copy, once committed. */
    var vaultHash: String? = null

    /** False once another app edited the original before a copy existed (tags are not modelled). */
    var tracked = true

    /** Another app put the original in the system bin (it is still in MediaStore). */
    var trashed = false

    /**
     * The restore started while the original was unreachable (hidden by a partial grant, in the
     * bin) but still in MediaStore: the restored copy then rightly lives next to it.
     */
    var duplicateOk = false

    /** Another app changed or deleted the original after the copy: never enqueued again. */
    var forked = false
    var restoredId: Long? = null
    val name get() = if (isVideo) "VID_$id.mp4" else "IMG_$id.jpg"

    fun setBytes(new: ByteArray?) {
        bytes = new
        if (new != null) lastHash = hex(sha(new))
    }

    fun currentHash(): String = lastHash
}

class RawJob(
    val originalId: Long,
    val vaultId: Long,
    val state: String,
    val fileName: String,
    val thumbName: String,
    val tmpNames: String?,
    val attempts: Int,
    val lastError: String?,
)

class RawItem(
    val vaultId: Long,
    val state: String,
    val originalId: Long?,
    val originalUri: String?,
    val originalVolume: String?,
    val originalFingerprint: String?,
    val fileName: String,
    val thumbName: String?,
    val meta: ByteArray,
    val restoreUri: String?,
    val restoreAttempts: Int,
    val lastError: String?,
)

class Snap(val jobs: Map<Long, RawJob>, val items: Map<Long, RawItem>, val mediaIds: List<Long>)

enum class Cond { LOW_SPACE, LOW_EXTERNAL_SPACE, KEYS_DOWN, NO_LOCATION_ACCESS }

/**
 * The model-based world of `VaultInvariantTest`: real Room, [VaultMover], [VaultOriginals],
 * [VaultMoveWorker], [MediaSyncer] and [VaultCipher] over a fake MediaStore, with random
 * operations, injected failures and crashes (a crash builds new instances over the same database,
 * storage and MediaStore, then sweeps). After every operation [check] proves the vault's safety
 * invariants (I1 to I8 of the test's KDoc). [log] is the reproducible operation log.
 */
class World(
    root: File,
    val db: VeilDatabase,
    seed: Long,
    /** Explicit original sizes (no random tags); null draws 4 to 8 random photos and videos. */
    private val initialSizes: List<Int>? = null,
) {
    private val rnd = Random(seed)
    val logLines = ArrayList<String>()
    fun log(line: String) {
        logLines += line
    }

    val faults = Faults()
    private val plainKeys = InMemoryVaultKeyProvider()
    val keys = ChaosKeys(plainKeys, faults)
    val cipher = VaultCipher(keys)
    private val checkCipher = VaultCipher(plainKeys)
    var space = Long.MAX_VALUE
    var externalSpace = Long.MAX_VALUE
    private var skew = 0L
    val clock: () -> Long = { System.currentTimeMillis() + skew }
    val storage = VaultStorage(File(root, "vault"), clock, usableSpace = { space })
    private val vaultRoot = File(root, "vault")

    val dao get() = db.vaultDao()
    val mediaDao get() = db.mediaDao()
    val tagDao get() = db.tagDao()

    /** MediaStore: the source the syncer reads, the original bytes by uri, and the writer side. */
    val source = FakeMediaStoreSource()
    val store = HashMap<String, ByteArray>()
    val access = FakeMediaAccessRepository()
    private val syncState = InMemorySyncStateStore()
    val writerInner = FakeMediaStoreWriter(source)
    val writer = ChaosWriter(writerInner, faults)
    val thumbnails = FakeThumbnailMaker()
    private val details = FakeOriginalDetails()
    val scheduler = FakeVaultMoveScheduler()
    private var generation = 1L

    val photos = ArrayList<Photo>()
    private val photoById = HashMap<Long, Photo>()
    val regularTags = ArrayList<Long>()
    val privateTags = ArrayList<Long>()
    private val usedSizes = HashSet<Int>()
    private var nextSize = 1_000

    /** Ids handed to `enqueueMoveIn` by an operation: nothing else may ever get a job (I7). */
    val explicit = HashSet<Long>()
    private val vaultToPhoto = HashMap<Long, Photo>()
    private val everVaultIds = TreeSet<Long>()
    private var legalityPrev = Snap(emptyMap(), emptyMap(), emptyList())
    private var eventPrev = Snap(emptyMap(), emptyMap(), emptyList())

    lateinit var syncer: MediaSyncer
    lateinit var originals: VaultOriginals
    lateinit var mover: VaultMover
    lateinit var repo: RoomVaultRepository
    private var silentMode = 0

    private val consentFactory = ConsentRequestFactory { kind, items ->
        FakeConsentRequest(kind, items.map { it.id })
    }
    private val sender = SilentConsentSender { request ->
        when (silentMode) {
            0 -> false

            1 -> {
                deleteByConsent(request.mediaIds)
                true
            }

            else -> {
                deleteByConsent(request.mediaIds.filter { rnd.nextBoolean() })
                true
            }
        }
    }

    private var locationDenied = false
    private val reader = WorldReader()

    private inner class WorldReader : OriginalReader {
        override fun canReadOriginals(): Boolean = !locationDenied

        override fun open(uri: String): InputStream {
            if (locationDenied) throw LocationAccessNeededException()
            return ByteArrayInputStream(store[uri] ?: throw FileNotFoundException("gone: $uri"))
        }
    }

    // --- Wiring

    fun boot() {
        syncer = MediaSyncer(source, mediaDao, syncState, access, db.trashDao())
        originals = VaultOriginals(dao, mediaDao, syncer, consentFactory, storage, cipher, keys)
        mover = VaultMover(
            dao,
            mediaDao,
            keys,
            cipher,
            storage,
            reader,
            thumbnails,
            details,
            { step ->
                observeLegality("probe $step")
                if (faults.cancelProbe == step) {
                    faults.cancelProbe = null
                    throw CancellationException("stopped after $step")
                }
                if (faults.probe == step) {
                    faults.probe = null
                    throw SimulatedCrash(step)
                }
            },
            writer,
            syncer,
            { externalSpace },
            { step ->
                observeLegality("outProbe $step")
                if (faults.cancelOutProbe == step) {
                    faults.cancelOutProbe = null
                    throw CancellationException("stopped after $step")
                }
                if (faults.outProbe == step) {
                    faults.outProbe = null
                    throw SimulatedOutCrash(step)
                }
            },
            clock,
        )
        repo = RoomVaultRepository(dao, storage, scheduler, originals)
    }

    suspend fun setup() {
        boot()
        regularTags += (1..3).map {
            tagDao.insert(TagEntity(name = "Regular$it", isPrivate = false, isBuiltIn = false))
        }
        privateTags += 1L
        privateTags +=
            tagDao.insert(TagEntity(name = "Secret", isPrivate = true, isBuiltIn = false))
        val sizes = initialSizes ?: List(4 + rnd.nextInt(5)) {
            if (rnd.nextInt(8) == 0) 66_000 + rnd.nextInt(80_000) else 300 + rnd.nextInt(3_000)
        }
        sizes.forEachIndexed { index, wanted ->
            val id = (index + 1).toLong()
            val size = uniqueSize(wanted)
            val video = initialSizes == null && rnd.nextInt(3) == 0
            val photo = Photo(id, video, randomBytes(size, id * 7919))
            photos += photo
            photoById[id] = photo
            publishOriginal(photo)
        }
        access.current = MediaAccess.FULL
        syncer.sync()
        if (initialSizes == null) {
            for (p in photos) {
                for (tag in regularTags + privateTags) if (rnd.nextInt(4) == 0) p.tags += tag
                p.fav = rnd.nextInt(4) == 0
                if (p.tags.isNotEmpty()) tagDao.assign(listOf(p.id), p.tags.toList())
                if (p.fav) mediaDao.addFavorite(FavoriteEntity(p.id, 1))
            }
        }
        check("setup")
    }

    private fun uniqueSize(wanted: Int): Int {
        var size = maxOf(wanted, nextSize)
        while (!usedSizes.add(size)) size++
        nextSize = size + 1
        return size
    }

    private fun publishOriginal(p: Photo) {
        val bytes = checkNotNull(p.bytes)
        val row = if (p.isVideo) {
            videoRow(p.id, generation++, size = bytes.size.toLong())
        } else {
            mediaRow(p.id, generation++, size = bytes.size.toLong())
        }
        store[row.uri] = bytes
        source.add(row)
    }

    private fun uriOf(p: Photo): String = if (p.isVideo) {
        "content://media/$PRIMARY/video/media/${p.id}"
    } else {
        "content://media/$PRIMARY/images/media/${p.id}"
    }

    // --- Raw (synchronous) reads: used inside probes too

    private fun <T> query(sql: String, map: (Cursor) -> T): List<T> =
        db.openHelper.readableDatabase.query(sql).use { c ->
            val out = ArrayList<T>()
            while (c.moveToNext()) out += map(c)
            out
        }

    private fun Cursor.str(name: String): String = getString(getColumnIndexOrThrow(name))

    private fun Cursor.strOrNull(name: String): String? =
        getColumnIndexOrThrow(name).let { if (isNull(it)) null else getString(it) }

    private fun Cursor.lng(name: String): Long = getLong(getColumnIndexOrThrow(name))

    private fun Cursor.lngOrNull(name: String): Long? =
        getColumnIndexOrThrow(name).let { if (isNull(it)) null else getLong(it) }

    private fun Cursor.int(name: String): Int = getInt(getColumnIndexOrThrow(name))

    fun observe(): Snap {
        val jobs = query("SELECT * FROM vault_job") {
            RawJob(
                it.lng("originalMediaId"),
                it.lng("vaultId"),
                it.str("state"),
                it.str("fileName"),
                it.str("thumbName"),
                it.strOrNull("tmpNames"),
                it.int("attempts"),
                it.strOrNull("lastError"),
            )
        }
        val items = query("SELECT * FROM vault_item") {
            RawItem(
                it.lng("mediaId"),
                it.str("state"),
                it.lngOrNull("originalMediaId"),
                it.strOrNull("originalUri"),
                it.strOrNull("originalVolume"),
                it.strOrNull("originalFingerprint"),
                it.str("fileName"),
                it.strOrNull("thumbName"),
                it.getBlob(it.getColumnIndexOrThrow("metaBlob")),
                it.strOrNull("restoreUri"),
                it.int("restoreAttempts"),
                it.strOrNull("lastError"),
            )
        }
        val ids = query("SELECT id FROM media") { it.lng("id") }
        return Snap(jobs.associateBy { it.vaultId }, items.associateBy { it.vaultId }, ids)
    }

    private fun tagsOfRow(id: Long): Set<Long> =
        query("SELECT tagId FROM media_tags WHERE mediaId = $id") { it.lng("tagId") }.toSet()

    private fun isFavoriteRow(id: Long): Boolean =
        query("SELECT mediaId FROM favorites WHERE mediaId = $id") {
            it.lng("mediaId")
        }.isNotEmpty()

    fun names(dir: String): Set<String> = File(vaultRoot, dir).list()?.toSet() ?: emptySet()

    /** `dir/name` to a hash of the content, for every file of items, thumbs and tmp. */
    fun fs(): Map<String, String> = buildMap {
        for (dir in listOf("items", "thumbs", "tmp")) {
            File(vaultRoot, dir).listFiles().orEmpty().filter { it.isFile }.forEach {
                put("$dir/${it.name}", hex(sha(it.readBytes())))
            }
        }
    }

    fun metaOf(item: RawItem): VaultMeta = VaultMeta.fromJsonBytes(
        checkCipher.decryptBytes(item.meta, item.vaultId, VaultCipher.Purpose.META),
    )

    private fun hexToBytes(hex: String) = ByteArray(hex.length / 2) {
        hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
    }

    private fun verifyItem(item: RawItem): Boolean {
        if (item.fileName !in names("items")) return false
        val meta = metaOf(item)
        return checkCipher.verify(
            storage.itemFile(item.fileName),
            item.vaultId,
            VaultCipher.Sealed(meta.plainSize, hexToBytes(meta.sha256)),
        )
    }

    fun violation(message: String): Nothing = throw InvariantViolation(message)

    private fun photoOfName(name: String): Photo? = photos.firstOrNull { it.name == name }

    // --- I6: state machine, observed at every probe and after every operation

    private val jobMoves = mapOf(
        "QUEUED" to setOf("QUEUED", "RUNNING", "FAILED"),
        "RUNNING" to setOf("RUNNING", "QUEUED", "FAILED"),
        "FAILED" to setOf("FAILED", "QUEUED", "RUNNING"),
    )
    private val itemMoves = mapOf(
        "ENCRYPTED" to setOf("ENCRYPTED", "SECURED", "RESTORING"),
        "SECURED" to setOf("SECURED", "RESTORING"),
        // SECURED again: a private tag arrived and the restore was undone (ReSecured).
        "RESTORING" to setOf("RESTORING", "SECURED"),
    )
    private val everItems = HashSet<Long>()

    /** Vault ids the user deleted for good (Task 18): gone for ever, never to come back. */
    private val deletedVaultIds = TreeSet<Long>()

    private fun observeLegality(where: String) {
        val cur = observe()
        val prev = legalityPrev
        val oldest = everVaultIds.firstOrNull()
        for ((vid, job) in cur.jobs) {
            photoById[job.originalId]?.let { vaultToPhoto.getOrPut(vid) { it } }
            val before = prev.jobs[vid]
            if (before == null) {
                if (vid in everVaultIds) violation("I6 vault id $vid reused ($where)")
                if (oldest != null && vid >= oldest) {
                    violation("I6 vault id $vid is not below every earlier id ($oldest) ($where)")
                }
                if (job.originalId !in explicit) {
                    violation("I7 job for ${job.originalId} nobody enqueued ($where)")
                }
            } else if (job.state !in jobMoves.getValue(before.state)) {
                violation("I6 job $vid ${before.state} -> ${job.state} ($where)")
            }
        }
        for (vid in prev.jobs.keys - cur.jobs.keys) {
            if (cur.items[vid] == null && vid !in everItems) {
                violation("I6 job $vid vanished without an item ($where)")
            }
        }
        for ((vid, item) in cur.items) {
            val before = prev.items[vid]
            if (before == null) {
                if (vid in everItems) violation("I6 item $vid came back ($where)")
                if (vid !in prev.jobs && vid !in everVaultIds) {
                    violation("I6 item $vid without a journal job ($where)")
                }
                if (item.state == "RESTORING" && vid !in prev.jobs && vid !in everItems) {
                    violation("I6 item $vid born RESTORING ($where)")
                }
            } else if (item.state !in itemMoves.getValue(before.state)) {
                violation("I6 item $vid ${before.state} -> ${item.state} ($where)")
            }
            if (item.state == "SECURED" && (
                    item.originalId != null || item.originalUri != null ||
                        item.originalVolume != null || item.originalFingerprint != null
                    )
            ) {
                violation("I6 SECURED item $vid keeps original columns ($where)")
            }
            if (item.state == "ENCRYPTED" && (
                    item.originalId == null || item.originalFingerprint == null
                    )
            ) {
                violation("I6 ENCRYPTED item $vid lost its original ($where)")
            }
            if (item.restoreUri != null && item.state != "RESTORING") {
                violation("I6 item $vid has restoreUri while ${item.state} ($where)")
            }
        }
        for (vid in prev.items.keys - cur.items.keys) {
            if (prev.items.getValue(vid).state == "SECURED" && vid !in deletedVaultIds) {
                violation("I6 SECURED item $vid vanished ($where)")
            }
            if (vid in cur.mediaIds) violation("I6 item $vid gone but its vault row stays ($where)")
        }
        everVaultIds += cur.jobs.keys
        everVaultIds += cur.items.keys
        everItems += cur.items.keys
        legalityPrev = cur
    }

    // --- Operations

    private suspend fun guarded(label: String, block: suspend () -> Unit) {
        log("op: $label")
        try {
            block()
        } catch (e: SimulatedCrash) {
            crashed(e)
        } catch (e: SimulatedOutCrash) {
            crashed(e)
        } catch (e: ChaosCrash) {
            crashed(e)
        }
        check(label)
    }

    private suspend fun crashed(e: Throwable) {
        log("  CRASH: ${e.message}")
        restart()
    }

    /** A process restart: new instances over the same database, storage and MediaStore, then a sweep. */
    suspend fun restart() {
        log("  -- process restart")
        boot()
        for (job in observe().jobs.values.filter { it.state == "RUNNING" }) {
            // A crash mid-copy leaves a partial tmp file that the journal names.
            job.tmpNames?.split(',')?.filter { it.isNotEmpty() }?.firstOrNull()?.let { name ->
                val file = storage.tmpFile(name)
                if (!file.exists() && rnd.nextBoolean()) {
                    file.parentFile?.mkdirs()
                    file.writeBytes(randomBytes(100, 5))
                }
            }
        }
        storage.sweep(
            dao.fileNames(),
            dao.thumbNames(),
            knownTmpNames = dao.knownTmpNames(),
        )
    }

    suspend fun randomOp() {
        when (rnd.nextInt(106)) {
            in 0..11 -> guarded("enqueue") { opEnqueue() }

            in 12..23 -> guarded("runJob") { opRunJob(null) }

            in 24..29 -> guarded("runWorker") { opWorker() }

            in 30..33 -> guarded("stopJob") { opRunJob(rnd.nextInt(6)) }

            in 34..41 -> guarded("consent") { opConsent(rnd.nextInt(5)) }

            in 42..45 -> guarded("removePrivate") { opRemovePrivate() }

            in 46..51 -> guarded("enqueueOut") { opEnqueueOut() }

            in 52..60 -> guarded("runOut") { opRunOut(null) }

            in 61..63 -> guarded("stopOut") { opRunOut(rnd.nextInt(6)) }

            in 64..71 -> guarded("sync") { opSync(rnd.nextInt(6)) }

            in 72..80 -> guarded("tag") { opTag() }

            in 81..85 -> guarded("otherApp") { opOtherApp() }

            in 86..91 -> guarded("arm") { opArm() }

            in 92..93 -> guarded("kill") {
                log("  hard kill")
                restart()
            }

            in 94..96 -> guarded("condition") { opCondition() }

            in 97..98 -> guarded("reconcile") { opReconcile() }

            in 100..105 -> guarded("delete") { opDelete() }

            else -> guarded("sweep48h") { sweepAfterJump() }
        }
    }

    private fun pick(photos: List<Photo>): Photo? =
        if (photos.isEmpty()) null else photos[rnd.nextInt(photos.size)]

    private suspend fun opEnqueue() {
        val pool = photos.filter { it.bytes != null && !it.forked }
        val chosen = pool.shuffled(rnd).take(1 + rnd.nextInt(3))
        if (chosen.isEmpty()) return log("  nothing to enqueue")
        val ids =
            chosen.map { it.id } +
                if (rnd.nextInt(4) == 0) listOf(chosen.first().id) else emptyList()
        val hadJob = ids.filter { dao.job(it) != null }.toSet()
        explicit += ids
        val created = repo.enqueueMoveIn(ids)
        log("  enqueue $ids -> $created new")
        for (id in ids) {
            if (id !in hadJob && dao.job(id) != null) {
                val p = photoById.getValue(id)
                p.protectedHash = p.bytes?.let { hex(sha(it)) }
            }
        }
    }

    private suspend fun opRunJob(stopAfter: Int?) {
        val jobs = observe().jobs.values.filter {
            it.state != "FAILED" || rnd.nextInt(4) == 0
        }
        if (jobs.isEmpty()) return log("  no job")
        runMoveIn(jobs[rnd.nextInt(jobs.size)].originalId, stopAfter)
    }

    suspend fun runMoveIn(originalId: Long, stopAfter: Int?): MoveInResult {
        val before = observe()
        val fsBefore = fs()
        val storeBefore = storeHashes()
        var polls = 0
        val shouldContinue: () -> Boolean =
            if (stopAfter == null) ({ true }) else ({ polls++ < stopAfter })
        val job = before.jobs.values.firstOrNull { it.originalId == originalId }
        val result = mover.moveIn(originalId, shouldContinue)
        log("  moveIn($originalId, stopAfter=$stopAfter) -> $result")
        if (result is MoveInResult.Failed || result == MoveInResult.Stopped) {
            checkNotNull(job) { "a result without a job" }
            val after = observe()
            if (storeHashes() != storeBefore) violation("I8 the original changed: $result")
            val extra = fs().keys - fsBefore.keys
            if (extra.isNotEmpty()) violation("I8 $result left new files $extra")
            checkVaultFilesUntouched(before, fsBefore)
            if (after.items[job.vaultId] != null) violation("I8 $result but an item was committed")
            val jobAfter = after.jobs[job.vaultId] ?: violation("I8 $result lost the job")
            if (result == MoveInResult.Stopped) {
                if (jobAfter.state != "QUEUED" || jobAfter.tmpNames != null ||
                    jobAfter.attempts != job.attempts
                ) {
                    violation("I8 Stopped did not leave a clean QUEUED job: ${jobAfter.state}")
                }
            }
            if (result is MoveInResult.Failed &&
                result.reason == MoveFailure.LOCATION_ACCESS_NEEDED &&
                (jobAfter.state != "QUEUED" || jobAfter.attempts != job.attempts)
            ) {
                violation("I8 waiting for the location permission counted or failed the job")
            }
        }
        return result
    }

    private fun storeHashes(): Map<String, String> = store.mapValues { hex(sha(it.value)) }

    private fun checkVaultFilesUntouched(before: Snap, fsBefore: Map<String, String>) {
        val now = fs()
        for (item in before.items.values) {
            for (key in listOfNotNull(
                "items/${item.fileName}",
                item.thumbName?.let { "thumbs/$it" },
            )) {
                if (fsBefore[key] != null && now[key] != fsBefore[key]) {
                    violation("I8 a failure touched the encrypted copy $key")
                }
            }
        }
    }

    private suspend fun opWorker(
        silent: Int = rnd.nextInt(3),
        manage: Boolean = rnd.nextBoolean(),
        // A third of the passes run the REAL reconcile (before the silent deletion), so the
        // reconcile and the deletion are exercised together; the others keep the no-op. The
        // settle always does: a restore a reconcile queues in the last pass would stay stuck.
        realReconcile: Boolean = rnd.nextInt(3) == 0,
    ) {
        silentMode = silent
        access.canManage = manage
        if (realReconcile) markDuplicatesOfReconcile()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val worker = TestListenableWorkerBuilder<VaultMoveWorker>(context)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker = VaultMoveWorker(
                        appContext,
                        workerParameters,
                        dao,
                        mover,
                        originals,
                        sender,
                        access,
                        RoomVaultSweeper(dao, storage),
                        reader,
                        if (realReconcile) repo else VaultReconciler { VaultMoveOutOutcome(0) },
                    )
                },
            ).build()
        try {
            val result = worker.doWork()
            log(
                "  worker(canManage=$manage, silent=$silent, reconcile=$realReconcile) -> $result",
            )
        } finally {
            access.canManage = false
        }
    }

    private suspend fun opConsent(mode: Int) {
        val request = originals.request() ?: return log("  no request")
        log("  request ${request.mediaIds}, mode $mode")
        when (mode) {
            0 -> originals.complete(request, granted = false)

            1, 2 -> {
                deleteByConsent(request.mediaIds)
                originals.complete(request, granted = true)
            }

            3 -> {
                deleteByConsent(request.mediaIds.filter { rnd.nextBoolean() })
                originals.complete(request, granted = true)
            }

            else -> {
                // MediaStore deleted them, then the process died before the database heard of it.
                deleteByConsent(request.mediaIds)
                log("  CRASH between the system deletion and complete()")
                restart()
            }
        }
    }

    /** Asks for the deletion of every ENCRYPTED original, grants it and completes it. */
    suspend fun grantAll() {
        // The deletion only offers PRIVATE items (an un-privated one goes back to its original):
        // the user keeps the private tag through the dialog, and the scenario goes on without it.
        val bare = observe().items.values.filter { it.state == "ENCRYPTED" }.map { it.vaultId }
            .filter { vid -> !hasPrivateTag(vid) }
        if (bare.isNotEmpty()) tagDao.assign(bare, listOf(privateTags.first()))
        try {
            val request = originals.request() ?: return
            deleteByConsent(request.mediaIds)
            originals.complete(request, granted = true)
        } finally {
            if (bare.isNotEmpty()) tagDao.remove(bare, listOf(privateTags.first()))
        }
    }

    private fun hasPrivateTag(rowId: Long) = query(
        "SELECT 1 AS x FROM media_tags mt JOIN tags t ON t.id = mt.tagId " +
            "WHERE mt.mediaId = $rowId AND t.isPrivate = 1",
    ) { it.lng("x") }.isNotEmpty()

    /** The only place an original leaves the fake MediaStore on Veil's behalf (I2). */
    private fun deleteByConsent(ids: List<Long>) {
        for (id in ids) {
            val p = photoById[id] ?: violation("I2 consent asked to delete unknown id $id")
            val bytes = p.bytes ?: continue
            val item = observe().items.values.firstOrNull {
                it.originalId == id && it.state == "ENCRYPTED"
            } ?: violation("I2 original $id deleted without an ENCRYPTED item")
            // I10: an un-privated item gets its original BACK (reconcile), never deleted.
            val tagged = query(
                "SELECT 1 AS x FROM media_tags mt JOIN tags t ON t.id = mt.tagId " +
                    "WHERE mt.mediaId = ${item.vaultId} AND t.isPrivate = 1",
            ) { it.lng("x") }.isNotEmpty()
            if (!tagged) violation("I10 original $id deleted for an item without a private tag")
            if (!verifyItem(item)) violation("I2 original $id deleted, copy does not verify")
            if (metaOf(item).sha256 != hex(sha(bytes))) {
                violation("I2 original $id deleted, the copy holds other content")
            }
            if (item.thumbName != null && item.thumbName !in names("thumbs")) {
                violation("I2 original $id deleted, thumbnail file missing")
            }
            store.remove(uriOf(p))
            source.remove(id)
            p.setBytes(null)
            log("  consent deleted original $id")
        }
    }

    private suspend fun opRemovePrivate() {
        val snap = observe()
        val p = pick(
            photos.filter { p ->
                p.tracked &&
                    snap.items.values.any {
                        vaultToPhoto[it.vaultId] === p &&
                            it.state != "RESTORING"
                    } &&
                    p.tags.any { it in privateTags }
            },
        ) ?: return log("  nothing to un-private")
        val vid = snap.items.values.first { vaultToPhoto[it.vaultId] === p }.vaultId
        tagDao.remove(listOf(vid), privateTags)
        p.tags.removeAll(privateTags.toSet())
        log("  removed private tags of vault row $vid")
    }

    private suspend fun opEnqueueOut() {
        val snap = observe()
        val p = pick(
            photos.filter { p ->
                p.tracked && snap.items.values.any { vaultToPhoto[it.vaultId] === p } &&
                    p.tags.none { it in privateTags }
            },
        ) ?: return log("  nothing to move out")
        val vid = snap.items.values.first { vaultToPhoto[it.vaultId] === p }.vaultId
        val usable = query(
            "SELECT id FROM media WHERE id = ${p.id} AND isAvailable = 1 AND isTrashed = 0",
        ) { it.lng("id") }.isNotEmpty()
        if (!usable && p.bytes != null) p.duplicateOk = true
        val handled = repo.enqueueMoveOut(listOf(vid))
        log("  enqueueMoveOut($vid) -> $handled")
    }

    /**
     * Task 17: the reconcile (app start, end of a worker pass, after a tag change) queues the
     * move-out of EVERY vault item without a private tag, the same ones [opEnqueueOut] picks one by
     * one; and it NEVER gives a restore new attempts (I9).
     */
    private suspend fun opReconcile() {
        val before = observe()
        markDuplicatesOfReconcile()
        val outcome = repo.reconcile()
        log("  reconcile -> $outcome")
        val after = observe()
        for ((vid, was) in before.items) {
            val now = after.items[vid] ?: continue
            if (was.state == "RESTORING" && now.state == "RESTORING" &&
                now.restoreAttempts < was.restoreAttempts
            ) {
                violation("I9 reconcile reset the attempts of restoring item $vid")
            }
        }
    }

    /**
     * The model's bookkeeping for what a reconcile is about to restore (a restore whose original is
     * unusable may leave a known twin, like [opEnqueueOut]).
     */
    private suspend fun markDuplicatesOfReconcile() {
        val before = observe()
        for (p in photos) {
            if (p.bytes == null) continue
            val item = before.items.values.firstOrNull { vaultToPhoto[it.vaultId] === p }
            if (item == null || item.state == "RESTORING") continue
            // The row's own tags decide (an untracked photo has no model tags): a private one stays.
            if (hasPrivateTag(item.vaultId)) continue
            val usable = query(
                "SELECT id FROM media WHERE id = ${p.id} AND isAvailable = 1 AND isTrashed = 0",
            ) { it.lng("id") }.isNotEmpty()
            if (!usable) p.duplicateOk = true
        }
    }

    /**
     * Task 18, "Delete from the vault": the user permanently deletes one vault item. A SECURED one
     * is gone with its files, rows, tags and favorite (I11); a quarter of those deletions die
     * right after the transaction, before the files go (the sweep must clean them, I3). An item
     * still being secured or restored is refused and untouched (I12: a restore in flight is never
     * deleted).
     */
    private suspend fun opDelete() {
        val snap = observe()
        val item =
            snap.items.values.toList().let { if (it.isEmpty()) null else it[rnd.nextInt(it.size)] }
                ?: return log("  nothing to delete")
        deleteVaultItem(item.vaultId, dieAfterRows = item.state == "SECURED" && rnd.nextInt(4) == 0)
    }

    /** One user deletion of [vid], proving I11 / I12; [dieAfterRows] kills the process before the files go. */
    suspend fun deleteVaultItem(vid: Long, dieAfterRows: Boolean = false) {
        val item = observe().items.getValue(vid)
        val owner = vaultToPhoto[vid]
        if (dieAfterRows) {
            val result = dao.deleteSecuredItem(vid)
            log("  delete($vid) died after the rows: ${result.result}")
            deletedVaultIds += vid
            forgetOwner(owner)
            restart()
            return
        }
        val outcome = repo.deleteItems(listOf(vid))
        log("  delete($vid, ${item.state}) -> $outcome")
        val after = observe()
        if (item.state == "SECURED") {
            if (outcome != VaultDeleteOutcome(deleted = 1)) {
                violation("I11 deleting the secured item $vid answered $outcome")
            }
            deletedVaultIds += vid
            val files = fs().keys
            if ("items/${item.fileName}" in files) violation("I11 the file of item $vid survives")
            if (item.thumbName != null && "thumbs/${item.thumbName}" in files) {
                violation("I11 the thumbnail of item $vid survives")
            }
            forgetOwner(owner)
        } else {
            if (outcome != VaultDeleteOutcome(deleted = 0, busy = 1)) {
                violation("I12 deleting the ${item.state} item $vid answered $outcome")
            }
            val now = after.items[vid] ?: violation("I12 an in-flight item $vid was deleted")
            if (now.state !=
                item.state
            ) {
                violation("I12 deleting changed ${item.state} to ${now.state}")
            }
            if (vid !in after.mediaIds) violation("I12 the row of in-flight item $vid is gone")
            if (!verifyItem(now)) violation("I12 the copy of in-flight item $vid was damaged")
        }
    }

    /** The user chose to lose this content: it is no longer protected. */
    private fun forgetOwner(p: Photo?) {
        p?.protectedHash = null
        p?.vaultHash = null
    }

    private suspend fun opRunOut(stopAfter: Int?) {
        val restoring = observe().items.values.filter { it.state == "RESTORING" }
        if (restoring.isEmpty()) return log("  nothing restoring")
        runMoveOut(restoring[rnd.nextInt(restoring.size)].vaultId, stopAfter)
    }

    suspend fun runMoveOut(vaultId: Long, stopAfter: Int?): MoveOutResult {
        val before = observe()
        val fsBefore = fs()
        val rowsBefore = writerInner.liveRows.map { it.pending.uri }.toSet()
        var polls = 0
        val shouldContinue: () -> Boolean =
            if (stopAfter == null) ({ true }) else ({ polls++ < stopAfter })
        val itemBefore = before.items[vaultId]
        val result = mover.moveOut(vaultId, shouldContinue)
        log("  moveOut($vaultId, stopAfter=$stopAfter) -> $result")
        if (result is MoveOutResult.Failed || result == MoveOutResult.Stopped) {
            checkNotNull(itemBefore) { "a result without an item" }
            val after = observe()
            val item = after.items[vaultId] ?: violation("I8 $result lost the vault item")
            if (item.state != "RESTORING") violation("I8 $result left the item ${item.state}")
            checkVaultFilesUntouched(before, fsBefore)
            if (!verifyItem(item)) violation("I8 $result damaged the encrypted copy")
            val rowsAfter = writerInner.liveRows.map { it.pending.uri }.toSet()
            // A key failure happens before the leftover of an earlier crash is cleaned.
            val expected = if (item.restoreUri == null) {
                rowsBefore - itemBefore.restoreUri.orEmpty()
            } else {
                rowsBefore
            }
            if (rowsAfter != expected ||
                (item.restoreUri != null && item.restoreUri != itemBefore.restoreUri)
            ) {
                violation("I8 $result left restored rows $rowsAfter (before $rowsBefore)")
            }
            if (result == MoveOutResult.Stopped &&
                item.restoreAttempts != itemBefore.restoreAttempts
            ) {
                violation("I8 a stop counted as an attempt")
            }
        }
        return result
    }

    private suspend fun opSync(variant: Int) {
        source.failingVolumes = emptySet()
        source.hiddenFromIds = emptySet()
        when (variant) {
            0, 1 -> {
                access.current = MediaAccess.FULL
                source.selected = null
            }

            2 -> {
                access.current = MediaAccess.PARTIAL
                val ids = photos.filter { it.bytes != null }.map { it.id } +
                    writerInner.liveRows.map { it.pending.id }
                source.selected = ids.filter { rnd.nextBoolean() }.toSet()
            }

            3 -> access.current = MediaAccess.NONE

            4 -> {
                access.current = MediaAccess.FULL
                source.selected = null
                source.failingVolumes = setOf(PRIMARY)
            }

            else -> {
                access.current = MediaAccess.FULL
                source.selected = null
                source.hiddenFromIds = photos.map { it.id }.filter { rnd.nextBoolean() }.toSet()
            }
        }
        log("  sync access=${access.current} selected=${source.selected} variant=$variant")
        syncer.sync()
        source.failingVolumes = emptySet()
        source.hiddenFromIds = emptySet()
    }

    private suspend fun opTag() {
        val snap = observe()
        val p = pick(photos.filter { it.tracked && liveRowOf(it, snap) != null })
            ?: return log("  nothing to tag")
        val row = checkNotNull(liveRowOf(p, snap))
        val restoring = snap.items[row]?.state == "RESTORING"
        when (rnd.nextInt(6)) {
            0, 1 -> {
                val t = regularTags[rnd.nextInt(regularTags.size)]
                tagDao.assign(listOf(row), listOf(t))
                p.tags += t
                log("  assign regular $t to $row")
            }

            2 -> {
                val t = regularTags[rnd.nextInt(regularTags.size)]
                tagDao.remove(listOf(row), listOf(t))
                p.tags -= t
                log("  remove regular $t from $row")
            }

            3 -> {
                // Also onto a RESTORING row: the restore must then not publish the photo public.
                val t = privateTags[rnd.nextInt(privateTags.size)]
                tagDao.assign(listOf(row), listOf(t))
                p.tags += t
                log("  assign private $t to $row (restoring: $restoring)")
            }

            4 -> {
                val t = privateTags[rnd.nextInt(privateTags.size)]
                tagDao.remove(listOf(row), listOf(t))
                p.tags -= t
                log("  remove private $t from $row")
            }

            else -> {
                mediaDao.toggleFavorites(listOf(row), 2)
                p.fav = !p.fav
                log("  toggle favorite of $row")
            }
        }
    }

    private fun hasItem(p: Photo, snap: Snap) = snap.items.values.any {
        vaultToPhoto[it.vaultId] ===
            p
    }

    private fun opOtherApp() {
        val snap = observe()
        val p = pick(photos.filter { it.bytes != null && it.restoredId == null && !it.forked })
            ?: return log("  nothing for another app to touch")
        val item = hasItem(p, snap)
        val job = snap.jobs.values.any { it.originalId == p.id }
        val kind = rnd.nextInt(5)
        if (kind == 3) {
            // The system bin: still in MediaStore, but never a copy and never to be deleted.
            p.trashed = !p.trashed
            source.add(rowOf(p, checkNotNull(p.bytes).size, p.trashed))
            log("  another app ${if (p.trashed) "TRASHED" else "UNTRASHED"} original ${p.id}")
            return
        }
        if (kind == 4 && !item) {
            // An edit that keeps the size (same fingerprint): only before a copy exists, since
            // nothing can tell such an edit from the original afterwards (known limitation).
            val size = checkNotNull(p.bytes).size
            p.setBytes(randomBytes(size, p.id * 17 + generation))
            store[uriOf(p)] = checkNotNull(p.bytes)
            source.add(rowOf(p, size, p.trashed))
            log("  another app EDITED original ${p.id} keeping its size (job: $job)")
        } else if (kind <= 1 || kind == 4) {
            val size = uniqueSize(checkNotNull(p.bytes).size + 5)
            p.setBytes(randomBytes(size, p.id * 31 + size))
            store[uriOf(p)] = checkNotNull(p.bytes)
            source.add(rowOf(p, size, p.trashed))
            log("  another app EDITED original ${p.id} (copy exists: $item, job: $job)")
        } else {
            store.remove(uriOf(p))
            source.remove(p.id)
            p.setBytes(null)
            log("  another app DELETED original ${p.id} (copy exists: $item, job: $job)")
        }
        if (item) {
            p.forked = true
        } else {
            p.protectedHash = null
            p.tracked = false
        }
    }

    private fun rowOf(p: Photo, size: Int, trashed: Boolean) = if (p.isVideo) {
        videoRow(p.id, generation++, size = size.toLong(), isTrashed = trashed)
    } else {
        mediaRow(p.id, generation++, size = size.toLong(), isTrashed = trashed)
    }

    private suspend fun opArm() {
        fun bytesLimit() = if (rnd.nextInt(5) == 0) rnd.nextInt(120_000) else rnd.nextInt(3_000)
        when (rnd.nextInt(10)) {
            8 -> faults.cancelProbe = MoveStep.entries[rnd.nextInt(MoveStep.entries.size)]
            9 -> faults.cancelOutProbe = MoveOutStep.entries[rnd.nextInt(MoveOutStep.entries.size)]
            0 -> faults.probe = MoveStep.entries[rnd.nextInt(MoveStep.entries.size)]
            1 -> faults.outProbe = MoveOutStep.entries[rnd.nextInt(MoveOutStep.entries.size)]
            2 -> faults.encryptIoAfter = bytesLimit()
            3 -> faults.encryptCrashAfter = bytesLimit()
            4 -> faults.writerIoAfter = bytesLimit()
            5 -> faults.writerCrashAfter = bytesLimit()
            6 -> faults.failInsertOnce = true
            else -> faults.failPublishOnce = true
        }
        log("  armed: ${faults.describe()}")
    }

    private suspend fun opCondition() {
        val cond = Cond.entries[rnd.nextInt(Cond.entries.size)]
        log("  condition $cond for one operation")
        when (cond) {
            Cond.LOW_SPACE -> space = 0
            Cond.LOW_EXTERNAL_SPACE -> externalSpace = 0
            Cond.KEYS_DOWN -> keys.down = true
            Cond.NO_LOCATION_ACCESS -> locationDenied = true
        }
        thumbnails.result = when (rnd.nextInt(3)) {
            0 -> null
            else -> byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2)
        }
        thumbnails.failure = if (rnd.nextInt(4) == 0) IllegalStateException("thumb") else null
        try {
            if (rnd.nextBoolean()) opRunJob(null) else opRunOut(null)
        } finally {
            space = Long.MAX_VALUE
            externalSpace = Long.MAX_VALUE
            keys.down = false
            locationDenied = false
            thumbnails.result = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4)
            thumbnails.failure = null
        }
    }

    // --- I3 with a clock jump: nothing known is swept, everything unknown is

    suspend fun sweepAfterJump() {
        skew += 48L * 60 * 60 * 1000
        val snap = observe()
        val before = fs()
        val fileNames = dao.fileNames()
        val thumbNames = dao.thumbNames()
        val tmpNames = dao.knownTmpNames()
        val result = storage.sweep(fileNames, thumbNames, knownTmpNames = tmpNames)
        val after = fs()
        log("  sweep +48h -> $result")
        for (item in snap.items.values) {
            if ("items/${item.fileName}" in before && "items/${item.fileName}" !in after) {
                violation("I3 the sweep deleted the committed file of item ${item.vaultId}")
            }
            val thumb = item.thumbName?.let { "thumbs/$it" }
            if (thumb != null && thumb in before && thumb !in after) {
                violation("I3 the sweep deleted the thumbnail of item ${item.vaultId}")
            }
        }
        for (job in snap.jobs.values) {
            val keep = listOf("items/${job.fileName}", "thumbs/${job.thumbName}") +
                job.tmpNames?.split(',').orEmpty().filter { it.isNotEmpty() }.map { "tmp/$it" }
            for (key in keep) {
                if (key in before && key !in after) {
                    violation("I3 the sweep deleted $key of job ${job.vaultId} (${job.state})")
                }
            }
        }
        val knownKeys = fileNames.map { "items/$it" } + thumbNames.map { "thumbs/$it" } +
            tmpNames.map { "tmp/$it" }
        val orphans = after.keys - knownKeys.toSet()
        for (dir in listOf("items/", "thumbs/")) {
            val strays = orphans.filter { it.startsWith(dir) }
            if (strays.isEmpty()) continue
            // The mass-delete guard keeps a directory none of whose files is known.
            val guarded = result.skippedSuspicious &&
                after.keys.none { it.startsWith(dir) && it in knownKeys }
            if (!guarded) violation("I3 orphan files survive a sweep $strays")
        }
        val tmpStrays = orphans.filter { it.startsWith("tmp/") }
        if (tmpStrays.isNotEmpty()) violation("I3 stale tmp files survive a sweep $tmpStrays")
    }

    // --- Invariants

    private fun liveRowOf(p: Photo, snap: Snap): Long? {
        snap.items.values.firstOrNull { vaultToPhoto[it.vaultId] === p }?.let { return it.vaultId }
        p.restoredId?.let { if (it in snap.mediaIds) return it }
        if (p.id in snap.mediaIds && !p.forked) return p.id
        return null
    }

    private fun hashOfRow(id: Long, snap: Snap): String? = when {
        id < 0 -> snap.items[id]?.let { metaOf(it).sha256 }

        else -> photoById[id]?.currentHash()
            ?: writerInner.liveRows.firstOrNull { it.pending.id == id }?.let { hex(sha(it.bytes)) }
    }

    suspend fun check(label: String) {
        try {
            checkAll()
        } catch (e: InvariantViolation) {
            throw InvariantViolation("after '$label': ${e.message}")
        }
    }

    private suspend fun checkAll() {
        observeLegality("after operation")
        val snap = observe()
        applyEvents(snap)
        eventPrev = snap
        checkFilesMatchRows(snap)
        checkNoLoss(snap)
        checkTags(snap)
        checkVisible(snap)
        checkCarried()
        checkDeleted(snap)
    }

    /** I11: what the user deleted for good is gone from every table and never comes back. */
    private fun checkDeleted(snap: Snap) {
        for (vid in deletedVaultIds) {
            if (vid in snap.items) violation("I11 deleted item $vid came back")
            if (vid in snap.mediaIds) violation("I11 the media row of deleted item $vid came back")
            if (query("SELECT 1 FROM media_tags WHERE mediaId = $vid") { 1 }.isNotEmpty()) {
                violation("I11 tags of deleted item $vid survive")
            }
            if (query("SELECT 1 FROM favorites WHERE mediaId = $vid") { 1 }.isNotEmpty()) {
                violation("I11 the favorite of deleted item $vid survives")
            }
            if (snap.jobs.values.any { it.vaultId == vid }) {
                violation("I11 a journal job for deleted item $vid survives")
            }
        }
        val strayTags = query(
            "SELECT 1 FROM media_tags WHERE mediaId < 0 AND mediaId NOT IN (SELECT id FROM media)",
        ) { 1 }
        if (strayTags.isNotEmpty()) violation("I11 tags point at a vault row that is gone")
    }

    /** Model updates that follow what the pipeline did: a commit, a restore. */
    private fun applyEvents(cur: Snap) {
        val prev = eventPrev
        for (job in cur.jobs.values) {
            val p = photoById[job.originalId] ?: violation("I7 job for unknown ${job.originalId}")
            val known = vaultToPhoto[job.vaultId]
            if (known != null && known !== p) violation("vault id ${job.vaultId} changed owner")
            vaultToPhoto[job.vaultId] = p
        }
        for (job in prev.jobs.values) {
            vaultToPhoto.getOrPut(job.vaultId) {
                photoById.getValue(job.originalId)
            }
        }
        for ((vid, item) in cur.items) {
            val before = prev.items[vid]
            if (before?.state == "ENCRYPTED" && item.state == "SECURED") {
                // Secured by the consent path: the original must really be gone (or another photo).
                val p = vaultToPhoto.getValue(vid)
                val bytes = p.bytes
                if (bytes != null && hex(sha(bytes)) == metaOf(item).sha256) {
                    violation("I2 item $vid SECURED while its original still exists")
                }
            }
            if (before != null) continue
            val p = vaultToPhoto[vid] ?: violation("I6 item $vid has no known owner")
            p.vaultHash = metaOf(item).sha256
            val bytes = p.bytes
            if (bytes != null && p.vaultHash != hex(sha(bytes))) {
                violation("I1 item $vid holds other content than the original ${p.id}")
            }
            p.protectedHash = p.vaultHash
        }
        for ((vid, item) in prev.items) {
            if (item.state != "RESTORING" || cur.items[vid] != null) continue
            val p = vaultToPhoto.getValue(vid)
            val restored = writerInner.liveRows.firstOrNull {
                it.published && photoOfName(it.spec.displayName) === p &&
                    it.pending.id in cur.mediaIds
            } ?: violation("I1 restore of $vid finished but no restored row is indexed")
            p.restoredId = restored.pending.id
            if (p.tags.any { it in privateTags }) {
                violation("I4 the restore of $vid dropped the private tags ${p.tags}")
            }
            log("  restored photo ${p.id} as ${restored.pending.id}")
        }
    }

    private fun checkFilesMatchRows(snap: Snap) {
        val items = names("items")
        val thumbs = names("thumbs")
        for (item in snap.items.values) {
            if (item.fileName !in items) violation("I3 item ${item.vaultId} lost its file")
            if (item.thumbName != null && item.thumbName !in thumbs) {
                violation("I3 item ${item.vaultId} lost its thumbnail")
            }
            if (!verifyItem(item)) violation("I3 item ${item.vaultId} does not decrypt to its hash")
        }
    }

    private fun checkNoLoss(snap: Snap) {
        for (p in photos) {
            val want = p.protectedHash ?: continue
            val inStore = p.bytes?.let { hex(sha(it)) } == want
            val inVault = snap.items.values.any {
                vaultToPhoto[it.vaultId] === p && metaOf(it).sha256 == want && verifyItem(it)
            }
            val restored = writerInner.liveRows.any {
                it.published && photoOfName(it.spec.displayName) === p && hex(sha(it.bytes)) == want
            }
            if (!inStore && !inVault && !restored) {
                violation("I1 photo ${p.id} is lost: no original, vault copy or restored copy")
            }
        }
    }

    private fun checkTags(snap: Snap) {
        val privateSet = privateTags.toSet()
        for (p in photos) {
            val matching = snap.items.values.count { vaultToPhoto[it.vaultId] === p }
            val jobs = snap.jobs.values.count { it.originalId == p.id }
            if (matching > 1 || (matching == 1 && jobs > 0)) {
                violation("I6 photo ${p.id} has $matching items and $jobs jobs")
            }
            if (!p.tracked) continue
            val row = liveRowOf(p, snap) ?: continue
            val actual = tagsOfRow(row)
            if (actual != p.tags.toSet()) {
                violation("I4 row $row of photo ${p.id} has tags $actual, expected ${p.tags}")
            }
            if (isFavoriteRow(row) != p.fav) {
                violation("I4 row $row of photo ${p.id} favorite is ${!p.fav}, expected ${p.fav}")
            }
            if (p.restoredId == row && actual.any { it in privateSet } &&
                p.tags.none { it in privateSet }
            ) {
                violation("I4 restored row $row carries a private tag")
            }
        }
    }

    private suspend fun checkVisible(snap: Snap) {
        val revealed = privateTags.toList()
        val visible = mediaDao.visibleIds(snap.mediaIds, revealed).toSet()
        val page = mediaDao.paged(null, false, revealed)
            .load(PagingSource.LoadParams.Refresh(null, 1_000, false))
        val paged = (page as PagingSource.LoadResult.Page<Int, MediaWithFavorite>).data
            .map { it.media.id }.toSet()
        if (paged != visible) violation("I5 the grid shows $paged but visibleIds says $visible")
        val byHash = HashMap<String, MutableList<Long>>()
        for (id in visible) {
            val hash = hashOfRow(id, snap) ?: continue
            byHash.getOrPut(hash) { ArrayList() } += id
        }
        for ((hash, ids) in byHash) {
            if (ids.size < 2) continue
            val inFlight = snap.items.values.any {
                it.state == "RESTORING" &&
                    metaOf(it).sha256 == hash
            }
            val knownTwin = photos.any { it.duplicateOk && it.currentHash() == hash }
            if (!inFlight && !knownTwin) {
                violation("I5 the grid shows the same content twice: rows $ids")
            }
        }
    }

    private fun checkCarried() {
        val carried = query(
            "SELECT DISTINCT c.fingerprint AS fp FROM carried_tags c " +
                "JOIN tags t ON t.id = c.tagId WHERE t.isPrivate = 1",
        ) { it.str("fp") }.toSet()
        if (carried.isEmpty()) return
        val guarded = HashSet<String>()
        guarded +=
            query("SELECT fingerprint FROM media WHERE isVault = 1") { it.str("fingerprint") }
        for (p in photos) {
            val rid = p.restoredId ?: continue
            writerInner.liveRows.firstOrNull { it.pending.id == rid }?.let {
                guarded += mediaFingerprint(it.bytes.size.toLong(), 4_000, 3_000)
            }
        }
        val bad = carried.intersect(guarded)
        if (bad.isNotEmpty()) violation("I7 a private tag is carried for vault fingerprints $bad")
    }

    /** Settles the world (all faults off) and proves convergence; then the final checks. */
    suspend fun settle() {
        guarded("settle") {
            faults.disarm()
            keys.down = false
            space = Long.MAX_VALUE
            externalSpace = Long.MAX_VALUE
            access.current = MediaAccess.FULL
            access.canManage = false
            source.selected = null
            source.failingVolumes = emptySet()
            source.hiddenFromIds = emptySet()
            thumbnails.failure = null
            syncer.sync()
            repeat(MAX_SETTLE_ROUNDS) {
                opWorker(silent = 1, manage = true, realReconcile = true)
                val request = originals.request()
                if (request != null) {
                    deleteByConsent(request.mediaIds)
                    originals.complete(request, granted = true)
                }
                syncer.sync()
            }
            val snap = observe()
            val running = snap.jobs.values.filter { it.state != "FAILED" }
            if (running.isNotEmpty()) {
                violation("settle: jobs still pending ${running.map { it.vaultId to it.state }}")
            }
            val stuck = snap.items.values.filter {
                it.state == "RESTORING" && it.restoreAttempts < VaultMoveWorker.MAX_ATTEMPTS
            }
            if (stuck.isNotEmpty()) violation("settle: restores stuck ${stuck.map { it.vaultId }}")
        }
        guarded("final sweep") { sweepAfterJump() }
    }

    private companion object {
        const val MAX_SETTLE_ROUNDS = 7
    }
}
