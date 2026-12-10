package com.syes.mgalery.data.trash

import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomTrashRepositoryTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var trashDao: TrashDao
    private lateinit var syncer: MediaSyncer
    private lateinit var repository: RoomTrashRepository
    private val source = FakeMediaStoreSource()
    private val access = FakeMediaAccessRepository()

    /** When true, building a MediaStore request fails (it's a Binder call). */
    private var failCreate = false

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        trashDao = db.trashDao()
        syncer = MediaSyncer(source, mediaDao, InMemorySyncStateStore(), access, trashDao)
        repository = RoomTrashRepository(
            trashDao = trashDao,
            syncer = syncer,
            requests = { kind, items ->
                check(!failCreate) { "create failed" }
                FakeConsentRequest(kind, items.map { it.id })
            },
            clock = Clock.fixed(Instant.ofEpochMilli(42), ZoneOffset.UTC),
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `trash requests only pictures still in the timeline`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1), mediaEntity(2, isTrashed = true)))

        assertEquals(
            FakeConsentRequest(ConsentKind.TRASH, listOf(1)),
            repository.requestTrash(listOf(1, 2, 99)),
        )
        assertNull(repository.requestTrash(listOf(2)))
    }

    @Test
    fun `empty bin deletes everything in the bin`() = runTest {
        mediaDao.upsert(
            listOf(
                mediaEntity(1, isTrashed = true),
                mediaEntity(2, isTrashed = true),
                mediaEntity(3),
            ),
        )

        assertEquals(setOf(1L, 2L), repository.requestEmptyTrash()?.mediaIds?.toSet())
        assertEquals(ConsentKind.DELETE, repository.requestEmptyTrash()?.kind)
    }

    @Test
    fun `an approved trash re-reads the pictures and logs them`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val request = checkNotNull(repository.requestTrash(listOf(1)))
        // What MediaStore does once approved.
        source.add(mediaRow(1, generation = 1, isTrashed = true))

        repository.complete(request, granted = true)

        assertEquals(true, mediaDao.get(1)?.isTrashed)
        assertEquals(listOf(1L), trashDao.loggedIds())
    }

    @Test
    fun `an approved restore re-reads the pictures and forgets them`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        val request = checkNotNull(repository.requestRestore(listOf(1)))
        source.add(mediaRow(1, generation = 1))

        repository.complete(request, granted = true)

        assertEquals(false, mediaDao.get(1)?.isTrashed)
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `an approved delete drops the pictures and their log`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        val request = checkNotNull(repository.requestDelete(listOf(1)))
        source.remove(1)

        repository.complete(request, granted = true)

        assertNull(mediaDao.get(1))
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `complete survives a failed re-read`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val request = checkNotNull(repository.requestTrash(listOf(1)))
        source.add(mediaRow(1, generation = 1, isTrashed = true))
        source.failScanIds = true

        repository.complete(request, granted = true)

        // Left for the next sync to reconcile.
        assertEquals(false, mediaDao.get(1)?.isTrashed)
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `a failed MediaStore request means nothing to do`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1)))
        failCreate = true

        assertNull(repository.requestTrash(listOf(1)))
    }

    @Test
    fun `a declined request changes nothing`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val request = checkNotNull(repository.requestTrash(listOf(1)))

        repository.complete(request, granted = false)

        assertEquals(false, mediaDao.get(1)?.isTrashed)
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `auto-empty deletes only what Veil trashed and is still in the bin`() = runTest {
        source.add(
            mediaRow(1, isTrashed = true),
            mediaRow(2, isTrashed = true),
            mediaRow(3, isTrashed = true),
        )
        syncer.sync()
        trashDao.log(listOf(1, 2), now = 0) // 3 was trashed by another app
        // Restored elsewhere while Veil was away; same generation, so only the re-read sees it.
        source.add(mediaRow(2, generation = 2))

        assertEquals(
            FakeConsentRequest(ConsentKind.DELETE, listOf(1)),
            repository.requestAutoEmpty(),
        )
    }

    @Test
    fun `auto-empty does nothing without photo access`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        access.current = MediaAccess.NONE

        assertNull(repository.requestAutoEmpty())
    }
}
