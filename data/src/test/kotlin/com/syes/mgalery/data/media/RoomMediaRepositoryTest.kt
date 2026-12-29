package com.syes.mgalery.data.media

import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.vaultMediaEntity
import com.syes.mgalery.data.vault.VaultCorruptException
import com.syes.mgalery.data.vault.VaultItemMissingException
import com.syes.mgalery.data.vault.VaultKeyException
import com.syes.mgalery.data.vault.VaultLockedException
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomMediaRepositoryTest {

    private lateinit var db: VeilDatabase
    private lateinit var repository: RoomMediaRepository
    private val vaultReader = FakeVaultContentReader()

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        val source = FakeMediaStoreSource()
        val syncer = MediaSyncer(
            source,
            db.mediaDao(),
            InMemorySyncStateStore(),
            FakeMediaAccessRepository(),
            db.trashDao(),
        )
        repository = RoomMediaRepository(
            db.mediaDao(),
            syncer,
            source,
            MediaDetailsReader(ApplicationProvider.getApplicationContext()),
            vaultReader,
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `positionOf finds a picture within a tag search`() = runTest {
        db.mediaDao().upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 200),
                mediaEntity(3, sortKey = 300),
            ),
        )
        val beach = db.tagDao().insert(TagEntity(name = "Beach", isPrivate = false))
        db.tagDao().assign(listOf(1, 3), listOf(beach))
        val search = MediaFilter.Tagged(setOf(beach))

        assertEquals(0, repository.positionOf(search, 3))
        assertEquals(1, repository.positionOf(search, 1))
        assertNull(repository.positionOf(search, 2))
        assertNull(repository.positionOf(MediaFilter.Tagged(emptySet()), 1))
    }

    @Test
    fun `album positions are unchanged`() = runTest {
        db.mediaDao().upsert(
            listOf(mediaEntity(1, sortKey = 100), mediaEntity(2, sortKey = 200)),
        )

        assertEquals(0, repository.positionOf(MediaFilter.All, 2))
        assertEquals(1, repository.positionOf(MediaFilter.All, 1))
        assertNull(repository.positionOf(MediaFilter.Favorites, 1))
    }

    @Test
    fun `positionOf hides a private picture until its tag is revealed`() = runTest {
        db.mediaDao().upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 200),
                mediaEntity(3, sortKey = 300),
            ),
        )
        val ana = db.tagDao().insert(TagEntity(name = "Ana", isPrivate = true))
        db.tagDao().assign(listOf(3), listOf(ana))

        assertNull(repository.positionOf(MediaFilter.All, 3))
        assertEquals(1, repository.positionOf(MediaFilter.All, 1))
        assertEquals(0, repository.positionOf(MediaFilter.All, 3, setOf(ana)))
        assertEquals(2, repository.positionOf(MediaFilter.All, 1, setOf(ana)))
    }

    @Test
    fun `private browsing positions are inclusive`() = runTest {
        db.mediaDao().upsert(listOf(mediaEntity(1, sortKey = 100), mediaEntity(2, sortKey = 200)))
        val ana = db.tagDao().insert(TagEntity(name = "Ana", isPrivate = true))
        db.tagDao().assign(listOf(2), listOf(ana))

        assertEquals(0, repository.positionOf(MediaFilter.Private(null), 2))
        assertEquals(0, repository.positionOf(MediaFilter.Private(ana), 2))
        assertNull(repository.positionOf(MediaFilter.Private(null), 1))
    }

    private fun vaultDetails() = MediaDetails(
        name = "Real name.jpg",
        relativePath = "DCIM/Secret/",
        size = 7,
        width = 10,
        height = 20,
        mimeType = "image/jpeg",
        takenAt = 5,
        make = "Acme",
        model = null,
        iso = null,
        aperture = null,
        exposureSeconds = null,
        focalLengthMm = null,
        location = null,
    )

    @Test
    fun `details of a vault item come from the vault reader`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-3)))
        vaultReader.detailsResult = vaultDetails()

        assertEquals(vaultDetails(), repository.details(-3))
        assertEquals(listOf(-3L), vaultReader.detailsCalls)
    }

    @Test
    fun `details of a normal item never reach the vault reader`() = runTest {
        db.mediaDao().upsert(listOf(mediaEntity(1)))

        assertEquals("IMG_1.jpg", repository.details(1)?.name)
        assertEquals(emptyList<Long>(), vaultReader.detailsCalls)
    }

    @Test
    fun `a vault details failure is not available instead of a crash`() = runTest {
        db.mediaDao().upsert(listOf(vaultMediaEntity(-3)))
        val failures = listOf(
            VaultLockedException(),
            VaultItemMissingException(-3),
            VaultCorruptException(-3),
            VaultKeyException("no keys"),
        )
        for (failure in failures) {
            vaultReader.detailsFailure = failure
            assertNull(failure.javaClass.simpleName, repository.details(-3))
        }
    }

    @Test
    fun `details of an unknown vault id are null`() = runTest {
        vaultReader.detailsResult = vaultDetails()

        assertNull(repository.details(-9))
        assertEquals(emptyList<Long>(), vaultReader.detailsCalls)
    }
}
