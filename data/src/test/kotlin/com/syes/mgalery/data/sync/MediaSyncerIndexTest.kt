package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.VAULT_VOLUME
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.data.testing.vaultMediaEntity
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** `MediaSyncer.index`: puts NEW MediaStore ids into Room (a restored file) and nothing else. */
@RunWith(RobolectricTestRunner::class)
class MediaSyncerIndexTest {

    private lateinit var db: VeilDatabase
    private val source = FakeMediaStoreSource()
    private val access = FakeMediaAccessRepository()
    private lateinit var syncer: MediaSyncer

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        syncer = MediaSyncer(source, db.mediaDao(), InMemorySyncStateStore(), access, db.trashDao())
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `stores the new ids and answers true`() = runTest {
        source.add(mediaRow(5), mediaRow(6))

        assertTrue(syncer.index(PRIMARY, listOf(5, 6)))

        assertNotNull(db.mediaDao().get(5))
        assertNotNull(db.mediaDao().get(6))
        assertTrue(db.mediaDao().get(5)!!.isAvailable)
    }

    @Test
    fun `leaves an already indexed row untouched`() = runTest {
        db.mediaDao().upsert(listOf(mediaEntity(1).copy(name = "kept.jpg")))
        db.mediaDao().addFavorite(com.syes.mgalery.data.db.FavoriteEntity(1, 7))
        source.add(mediaRow(1), mediaRow(2))

        assertTrue(syncer.index(PRIMARY, listOf(1, 2)))

        assertEquals("kept.jpg", db.mediaDao().get(1)?.name)
        assertTrue(db.mediaDao().isFavorite(1))
        assertNotNull(db.mediaDao().get(2))
        assertEquals(listOf(listOf(2L)), source.scannedIds)
    }

    @Test
    fun `asks MediaStore for nothing when every id is indexed or there are none`() = runTest {
        db.mediaDao().upsert(listOf(mediaEntity(1)))
        source.add(mediaRow(1))

        assertTrue(syncer.index(PRIMARY, listOf(1)))
        assertTrue(syncer.index(PRIMARY, emptyList()))

        assertTrue(source.scannedIds.isEmpty())
    }

    @Test
    fun `never touches vault rows and ignores non-positive ids`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-1)))
        val before = db.mediaDao().get(-1)
        source.add(mediaRow(5))

        assertTrue(syncer.index(PRIMARY, listOf(-1, 0, 5)))

        assertEquals(before, db.mediaDao().get(-1))
        assertEquals(listOf(listOf(5L)), source.scannedIds)
    }

    @Test
    fun `the vault pseudo-volume is never scanned`() = runTest {
        source.mounted[VAULT_VOLUME] = "v1"
        source.add(mediaRow(5))

        assertFalse(syncer.index(VAULT_VOLUME, listOf(5)))

        assertTrue(source.scannedIds.isEmpty())
        assertNull(db.mediaDao().get(5))
    }

    @Test
    fun `an unmounted volume or no access answers false and stores nothing`() = runTest {
        source.add(mediaRow(5))

        assertFalse(syncer.index("ghost", listOf(5)))
        access.current = MediaAccess.NONE
        assertFalse(syncer.index(PRIMARY, listOf(5)))

        assertNull(db.mediaDao().get(5))
        assertTrue(source.scannedIds.isEmpty())
    }

    @Test
    fun `a failing MediaStore throws and stores nothing`() = runTest {
        source.add(mediaRow(5))
        source.failScanIds = true

        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { syncer.index(PRIMARY, listOf(5)) }
        }

        assertNull(db.mediaDao().get(5))
    }

    @Test
    fun `an id MediaStore does not have is simply not stored`() = runTest {
        source.add(mediaRow(5))

        assertTrue(syncer.index(PRIMARY, listOf(5, 6)))

        assertNotNull(db.mediaDao().get(5))
        assertNull(db.mediaDao().get(6))
    }
}
