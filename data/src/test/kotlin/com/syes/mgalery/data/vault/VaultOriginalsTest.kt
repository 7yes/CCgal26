package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.MediaUri
import com.syes.mgalery.data.db.RestoreStart
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.data.testing.vaultItemEntity
import com.syes.mgalery.data.testing.vaultMediaEntity
import com.syes.mgalery.data.trash.ConsentRequestFactory
import com.syes.mgalery.data.trash.RoomTrashRepository
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import java.time.Clock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Records what the factory was asked for; answers a [FakeConsentRequest]. */
class RecordingConsentFactory : ConsentRequestFactory {
    val created = mutableListOf<Pair<ConsentKind, List<MediaUri>>>()

    override fun create(kind: ConsentKind, items: List<MediaUri>): ConsentRequest {
        created += kind to items
        return FakeConsentRequest(kind, items.map { it.id })
    }
}

@RunWith(RobolectricTestRunner::class)
class VaultOriginalsTest {

    private lateinit var db: VeilDatabase
    private val source = FakeMediaStoreSource()
    private val access = FakeMediaAccessRepository()
    private val factory = RecordingConsentFactory()
    private lateinit var syncer: MediaSyncer
    private lateinit var originals: VaultOriginals
    private val dao get() = db.vaultDao()
    private val mediaDao get() = db.mediaDao()

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        syncer = MediaSyncer(source, mediaDao, InMemorySyncStateStore(), access, db.trashDao())
        originals = VaultOriginals(dao, mediaDao, syncer, factory)
    }

    @After
    fun tearDown() = db.close()

    /** An ENCRYPTED item [vaultId] whose original [original] is indexed (and in MediaStore). */
    private suspend fun givenEncrypted(
        vaultId: Long,
        original: Long,
        indexed: Boolean = true,
        size: Long = 1_000,
        trashed: Boolean = false,
        // Only a private item has its original offered for deletion (an un-privated one is
        // handed back to its original by the reconcile).
        private: Boolean = true,
    ) {
        if (indexed) {
            mediaDao.upsert(listOf(mediaEntity(original, size = size, isTrashed = trashed)))
            source.add(mediaRow(original, size = size, isTrashed = trashed))
        }
        mediaDao.upsert(listOf(vaultMediaEntity(vaultId)))
        dao.insertItem(vaultItemEntity(vaultId, VaultItemState.ENCRYPTED, original))
        if (private) {
            val tag = privateTag ?: db.tagDao().insert(
                TagEntity(name = "Vaulted", isPrivate = true),
            ).also { privateTag = it }
            db.tagDao().assign(listOf(vaultId), listOf(tag))
        }
    }

    private var privateTag: Long? = null

    private suspend fun stateOf(vaultId: Long) = dao.item(vaultId)!!.state

    private suspend fun tagIdsOf(id: Long) = db.tagDao().tagsOf(id, true, true).first().map {
        it.id
    }

    // --- request

    @Test
    fun `nothing encrypted gives no request`() = runTest {
        assertNull(originals.request())
        assertTrue(factory.created.isEmpty())
    }

    @Test
    fun `an original already gone secures its item at once and is not requested`() = runTest {
        givenEncrypted(-1, original = 10, indexed = false)

        assertNull(originals.request())

        assertEquals(VaultItemState.SECURED, stateOf(-1))
        assertNull(dao.item(-1)!!.originalMediaId)
        assertTrue(factory.created.isEmpty())
    }

    @Test
    fun `an original with another fingerprint is never requested and its item is secured`() =
        runTest {
            // Id 10 now holds a different photo (edited or reused id), with its own tag.
            givenEncrypted(-1, original = 10, size = 2_000)
            val own = db.tagDao().insert(TagEntity(name = "Own", isPrivate = true))
            db.tagDao().assign(listOf(10L), listOf(own))
            givenEncrypted(-2, original = 11)

            val request = originals.request()

            assertEquals(listOf(11L), request?.mediaIds)
            assertEquals(VaultItemState.SECURED, stateOf(-1))
            assertEquals(VaultItemState.ENCRYPTED, stateOf(-2))
            // The other photo is untouched, tags included.
            assertNotNull(mediaDao.get(10))
            assertEquals(listOf(own), tagIdsOf(10))
        }

    @Test
    fun `the request holds only valid originals and uses VAULT_ORIGINALS`() = runTest {
        givenEncrypted(-1, original = 10)
        givenEncrypted(-2, original = 11)
        givenEncrypted(-3, original = 12, trashed = true)
        givenEncrypted(-4, original = 13, indexed = false)

        val request = originals.request()

        assertEquals(ConsentKind.VAULT_ORIGINALS, request?.kind)
        assertEquals(setOf(10L, 11L), request?.mediaIds?.toSet())
        val created = factory.created.single()
        assertEquals(ConsentKind.VAULT_ORIGINALS, created.first)
        assertEquals(
            setOf(MediaUri(10, mediaDao.get(10)!!.uri), MediaUri(11, mediaDao.get(11)!!.uri)),
            created.second.toSet(),
        )
        // Trashed: left alone; gone: secured.
        assertEquals(VaultItemState.ENCRYPTED, stateOf(-3))
        assertEquals(VaultItemState.SECURED, stateOf(-4))
    }

    @Test
    fun `a request holds at most 500 originals and the rest wait for the next one`() = runTest {
        val total = 501
        mediaDao.upsert((1..total).map { mediaEntity(it.toLong()) })
        (1..total).forEach { source.add(mediaRow(it.toLong())) }
        mediaDao.upsert((1..total).map { vaultMediaEntity(-it.toLong()) })
        for (i in 1..total) {
            dao.insertItem(vaultItemEntity(-i.toLong(), VaultItemState.ENCRYPTED, i.toLong()))
        }
        val vaulted = db.tagDao().insert(TagEntity(name = "Vaulted", isPrivate = true))
        db.tagDao().assign((1..total).map { -it.toLong() }, listOf(vaulted))

        val first = checkNotNull(originals.request())
        assertEquals(500, first.mediaIds.size)
        // MediaStore deletes them.
        first.mediaIds.forEach { source.remove(it) }
        assertEquals(500, originals.complete(first, granted = true))

        val second = checkNotNull(originals.request())
        assertEquals(1, second.mediaIds.size)
        assertTrue(second.mediaIds.none { it in first.mediaIds })
    }

    // --- complete

    @Test
    fun `granted with the files gone secures the items and leaves no carried tags`() = runTest {
        givenEncrypted(-1, original = 10, private = false)
        givenEncrypted(-2, original = 11, private = false)
        val secret = db.tagDao().insert(TagEntity(name = "Secret", isPrivate = true))
        val trip = db.tagDao().insert(TagEntity(name = "Trip", isPrivate = false))
        for (id in listOf(10L, 11L, -1L, -2L)) {
            db.tagDao().assign(listOf(id), listOf(secret, trip))
        }
        val request = checkNotNull(originals.request())
        source.remove(10)
        source.remove(11)

        assertEquals(2, originals.complete(request, granted = true))

        assertEquals(VaultItemState.SECURED, stateOf(-1))
        assertEquals(VaultItemState.SECURED, stateOf(-2))
        assertNull(mediaDao.get(10))
        assertNull(mediaDao.get(11))
        assertTrue(mediaDao.carriedTags().isEmpty())
        assertEquals(setOf(secret, trip), tagIdsOf(-1).toSet())
        assertEquals(setOf(secret, trip), tagIdsOf(-2).toSet())
    }

    @Test
    fun `granted but a file still present keeps that item ENCRYPTED`() = runTest {
        givenEncrypted(-1, original = 10)
        givenEncrypted(-2, original = 11)
        val request = checkNotNull(originals.request())
        source.remove(10)

        assertEquals(1, originals.complete(request, granted = true))

        assertEquals(VaultItemState.SECURED, stateOf(-1))
        assertEquals(VaultItemState.ENCRYPTED, stateOf(-2))
        assertNotNull(mediaDao.get(11))
    }

    @Test
    fun `denied changes nothing`() = runTest {
        givenEncrypted(-1, original = 10)
        val request = checkNotNull(originals.request())
        source.remove(10)
        val scansBefore = source.scannedIds.size

        assertEquals(0, originals.complete(request, granted = false))

        assertEquals(VaultItemState.ENCRYPTED, stateOf(-1))
        assertNotNull(mediaDao.get(10))
        assertEquals(scansBefore, source.scannedIds.size)
    }

    @Test
    fun `an unreadable MediaStore secures nothing`() = runTest {
        givenEncrypted(-1, original = 10)
        val request = checkNotNull(originals.request())
        source.remove(10)
        source.failScanIds = true

        assertEquals(0, originals.complete(request, granted = true))

        assertEquals(VaultItemState.ENCRYPTED, stateOf(-1))
    }

    // --- the loop hazard, end to end

    @Test
    fun `a file restored after securing does not get the private tag back`() = runTest {
        givenEncrypted(-1, original = 10, private = false)
        val secret = db.tagDao().insert(TagEntity(name = "Secret", isPrivate = true))
        val trip = db.tagDao().insert(TagEntity(name = "Trip", isPrivate = false))
        db.tagDao().assign(listOf(10L, -1L), listOf(secret, trip))
        val request = checkNotNull(originals.request())
        source.remove(10)
        assertEquals(1, originals.complete(request, granted = true))

        // The user takes the private tag off the vault row; the move-out writes the file out.
        db.tagDao().remove(listOf(-1L), listOf(secret))
        assertEquals(RestoreStart.STARTED, dao.beginRestore(-1))
        source.add(mediaRow(20))
        syncer.sync()
        val restored = dao.finishRestore(-1, 20)

        assertTrue(restored.applied)
        assertEquals(listOf(trip), tagIdsOf(20))
        assertNull(dao.item(-1))
    }

    // --- the bin never handles these requests

    @Test
    fun `the trash repository ignores a VAULT_ORIGINALS request`() = runTest {
        val trash = RoomTrashRepository(db.trashDao(), syncer, factory, Clock.systemUTC())

        trash.complete(FakeConsentRequest(ConsentKind.VAULT_ORIGINALS, listOf(10L)), true)

        assertTrue(source.scannedIds.isEmpty())
    }
}
