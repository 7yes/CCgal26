package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.db.VAULT_VOLUME
import com.syes.mgalery.data.db.VaultItemState
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.data.testing.vaultItemEntity
import com.syes.mgalery.data.testing.vaultMediaEntity
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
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

/**
 * Vault rows (negative ids, the vault pseudo-volume) are not in MediaStore: the sync, refresh and
 * the tag-carry logic must neither touch them nor use them as tag donors or recipients.
 */
@RunWith(RobolectricTestRunner::class)
class MediaSyncerVaultTest {

    private lateinit var db: VeilDatabase
    private lateinit var dao: MediaDao
    private lateinit var trashDao: TrashDao
    private val source = FakeMediaStoreSource()
    private val stateStore = InMemorySyncStateStore()
    private val access = FakeMediaAccessRepository()
    private lateinit var syncer: MediaSyncer
    private var regularId = 0L
    private var privateId = 0L

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.mediaDao()
        trashDao = db.trashDao()
        syncer = MediaSyncer(source, dao, stateStore, access, trashDao)
    }

    @After
    fun tearDown() = db.close()

    // --- a. Vault rows survive every kind of sync

    @Test
    fun `vault rows survive full access syncs and a version change`() = runTest {
        seedVault()
        source.add(mediaRow(1, generation = 1), mediaRow(2, generation = 2))
        val before = vaultSnapshot()

        syncer.sync()
        assertEquals(before, vaultSnapshot())
        source.add(mediaRow(3, generation = 3))
        syncer.sync()
        assertEquals(before, vaultSnapshot())
        // A new MediaStore version: a verifying sync.
        source.mounted[PRIMARY] = "v2"
        syncer.sync()
        assertEquals(before, vaultSnapshot())
    }

    @Test
    fun `vault rows survive partial and no access`() = runTest {
        seedVault()
        source.add(mediaRow(1, generation = 1), mediaRow(2, generation = 2))
        syncer.sync()
        val before = vaultSnapshot()

        access.current = MediaAccess.PARTIAL
        source.selected = setOf(2L)
        syncer.sync()
        assertEquals(before, vaultSnapshot())
        access.current = MediaAccess.NONE
        syncer.sync()
        assertEquals(before, vaultSnapshot())
        access.current = MediaAccess.FULL
        source.selected = null
        syncer.sync()
        assertEquals(before, vaultSnapshot())
    }

    @Test
    fun `vault rows survive a first sync under partial access`() = runTest {
        seedVault()
        source.add(mediaRow(1, generation = 1), mediaRow(2, generation = 2))
        val before = vaultSnapshot()

        access.current = MediaAccess.PARTIAL
        source.selected = setOf(2L)
        syncer.sync()

        assertEquals(before, vaultSnapshot())
    }

    @Test
    fun `vault rows survive an unmounted volume and an empty MediaStore`() = runTest {
        source.mounted[CARD] = "s1"
        seedVault()
        source.add(mediaRow(1, generation = 1), mediaRow(2, generation = 2, volumeName = CARD))
        syncer.sync()
        val before = vaultSnapshot()

        source.mounted.remove(CARD)
        syncer.sync()
        assertEquals(before, vaultSnapshot())
        assertNull(stateStore.state.cursors[VAULT_VOLUME])

        source.remove(1)
        source.remove(2)
        source.mounted[CARD] = "s1"
        syncer.sync()
        assertEquals(before, vaultSnapshot())
        // Even with nothing mounted at all.
        source.mounted.clear()
        syncer.sync()
        assertEquals(before, vaultSnapshot())
    }

    @Test
    fun `vault rows survive a failing volume`() = runTest {
        seedVault()
        source.add(mediaRow(1, generation = 1))
        val before = vaultSnapshot()

        source.failIds = true
        syncer.sync()
        assertEquals(before, vaultSnapshot())
        source.failIds = false
        source.failScanIds = true
        source.add(mediaRow(2, generation = 2))
        syncer.sync()
        assertEquals(before, vaultSnapshot())
    }

    @Test
    fun `vault rows survive the one-time index rescan`() = runTest {
        source.add(mediaRow(1, generation = 1))
        syncer.sync()
        seedVault()
        val before = vaultSnapshot()
        stateStore.state = stateStore.state.copy(indexVersion = LEGACY_INDEX_VERSION)

        syncer.sync()

        assertEquals(before, vaultSnapshot())
        assertEquals(INDEX_VERSION, stateStore.state.indexVersion)
    }

    @Test
    fun `vault rows survive a refresh of their own id`() = runTest {
        seedVault()
        source.add(mediaRow(1, generation = 1))
        syncer.sync()
        val before = vaultSnapshot()
        val scansBefore = source.scannedIds.size

        assertTrue(syncer.refresh(listOf(VAULT_ID)))
        assertEquals(before, vaultSnapshot())
        assertTrue(syncer.refresh(listOf(VAULT_ID, 1L)))
        assertEquals(before, vaultSnapshot())
        // MediaStore is never asked for a vault id.
        assertTrue(source.scannedIds.drop(scansBefore).none { ids -> ids.any { it < 0 } })

        access.current = MediaAccess.PARTIAL
        assertTrue(syncer.refresh(listOf(VAULT_ID)))
        assertEquals(before, vaultSnapshot())
    }

    @Test
    fun `a vault volume reported as mounted is ignored by the sync`() = runTest {
        seedVault()
        source.add(mediaRow(1, generation = 1))
        source.mounted[VAULT_VOLUME] = "x"
        val before = vaultSnapshot()

        syncer.sync()
        syncer.refresh(listOf(VAULT_ID))

        assertEquals(before, vaultSnapshot())
        assertNull(stateStore.state.cursors[VAULT_VOLUME])
        assertTrue(source.scans.none { it.first == VAULT_VOLUME })
    }

    // --- b. Look-alikes never exchange tags

    @Test
    fun `a vault row and a photo with the same fingerprint never exchange tags`() = runTest {
        seedVault()
        // The photo exists before and after: untagged, then carrying its own regular tag.
        source.add(mediaRow(1, generation = 1))
        syncer.sync()
        assertEquals(emptySet<Long>(), tagIdsOf(1))
        assertEquals(setOf(regularId, privateId), tagIdsOf(VAULT_ID))

        val own = db.tagDao().insert(TagEntity(name = "Own", isPrivate = false))
        db.tagDao().assign(listOf(1L), listOf(own))
        source.mounted[PRIMARY] = "v2"
        syncer.sync()
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(1L)
        syncer.sync()
        access.current = MediaAccess.FULL
        source.selected = null
        syncer.sync()
        stateStore.state = stateStore.state.copy(indexVersion = LEGACY_INDEX_VERSION)
        syncer.sync()

        assertEquals(setOf(own), tagIdsOf(1))
        assertEquals(setOf(regularId, privateId), tagIdsOf(VAULT_ID))
    }

    @Test
    fun `a dropped photo's tags do not reach a look-alike vault row and a re-added one is clean`() =
        runTest {
            seedVault()
            val own = db.tagDao().insert(TagEntity(name = "Own", isPrivate = false))
            val ownPrivate = db.tagDao().insert(TagEntity(name = "Own secret", isPrivate = true))
            source.add(mediaRow(1, generation = 1))
            syncer.sync()
            db.tagDao().assign(listOf(1L), listOf(own, ownPrivate))
            source.mounted[PRIMARY] = "v2"
            source.remove(1)

            syncer.sync()

            assertNull(dao.get(1))
            assertEquals(setOf(regularId, privateId), tagIdsOf(VAULT_ID))
            // The photo's private tag is carried; the vault row's own tags are not.
            assertEquals(setOf(ownPrivate), db.mediaDao().carriedTags().map { it.tagId }.toSet())

            source.add(mediaRow(5, generation = 5))
            source.mounted[PRIMARY] = "v3"
            syncer.sync()

            // The new photo gets only what the dropped photo left, never the vault row's tags.
            assertEquals(setOf(ownPrivate), tagIdsOf(5))
            assertEquals(setOf(regularId, privateId), tagIdsOf(VAULT_ID))
        }

    @Test
    fun `a new photo does not inherit the tags of a look-alike vault row`() = runTest {
        seedVault()
        source.add(mediaRow(1, generation = 1))
        syncer.sync()
        source.add(mediaRow(2, generation = 2))
        syncer.sync()
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(3, generation = 3))
        syncer.sync()

        for (id in 1L..3L) assertEquals(emptySet<Long>(), tagIdsOf(id))
    }

    @Test
    fun `a photo's private tags do not reach a vault row when it is dropped`() = runTest {
        val vaultTag = seedVault()
        source.add(mediaRow(1, generation = 1))
        syncer.sync()
        val secret = db.tagDao().insert(TagEntity(name = "Other secret", isPrivate = true))
        db.tagDao().assign(listOf(1L), listOf(secret))
        source.remove(1)

        syncer.sync()

        assertNull(dao.get(1))
        assertEquals(vaultTag, tagIdsOf(VAULT_ID))
    }

    @Test
    fun `a vault row with a private tag does not hide a look-alike photo under partial access`() =
        runTest {
            seedVault()
            // Even a hidden vault row is no donor.
            dao.setAvailable(listOf(VAULT_ID), available = false)
            source.add(mediaRow(1, generation = 1), mediaRow(2, generation = 2))
            access.current = MediaAccess.PARTIAL
            source.selected = setOf(1L)
            syncer.sync()
            source.selected = setOf(1L, 2L)
            syncer.sync()

            assertEquals(emptySet<Long>(), tagIdsOf(1))
            assertEquals(emptySet<Long>(), tagIdsOf(2))
        }

    // --- c. The loop hazard

    @Test
    fun `a dropped original of an encrypted item carries nothing`() = runTest {
        val tags = seedVault(original = 10)
        source.add(mediaRow(10, generation = 10))
        syncer.sync()
        db.tagDao().assign(listOf(10L), listOf(privateId, regularId))
        source.remove(10)

        syncer.sync()

        assertNull(dao.get(10))
        assertEquals(emptyList<Any>(), dao.carriedTags())
        assertEquals(tags, tagIdsOf(VAULT_ID))
        assertTrue(dao.isFavorite(VAULT_ID))

        // The file is restored later as a new photo: it must stay public.
        source.add(mediaRow(20, generation = 20))
        syncer.sync()
        assertEquals(emptySet<Long>(), tagIdsOf(20))
    }

    @Test
    fun `a dropped original through refresh carries nothing, even while verifying`() = runTest {
        seedVault(original = 10)
        source.add(mediaRow(10, generation = 10))
        syncer.sync()
        db.tagDao().assign(listOf(10L), listOf(privateId, regularId))
        source.remove(10)
        // A MediaStore version change makes the refresh verify, which also carries regular tags.
        source.mounted[PRIMARY] = "v2"

        assertTrue(syncer.refresh(listOf(10L)))

        assertNull(dao.get(10))
        assertEquals(emptyList<Any>(), dao.carriedTags())
        source.add(mediaRow(20, generation = 20))
        syncer.sync()
        assertEquals(emptySet<Long>(), tagIdsOf(20))
        assertEquals(setOf(regularId, privateId), tagIdsOf(VAULT_ID))
    }

    @Test
    fun `a verifying sync that drops an original carries nothing`() = runTest {
        seedVault(original = 10)
        source.add(mediaRow(10, generation = 10))
        syncer.sync()
        db.tagDao().assign(listOf(10L), listOf(privateId, regularId))
        source.remove(10)
        source.mounted[PRIMARY] = "v2"

        syncer.sync()

        assertNull(dao.get(10))
        assertEquals(emptyList<Any>(), dao.carriedTags())
        source.add(mediaRow(20, generation = 20))
        syncer.sync()
        assertEquals(emptySet<Long>(), tagIdsOf(20))
    }

    @Test
    fun `a restored photo does not inherit from an original that is still indexed`() = runTest {
        // The original was never deleted (the user denied it) and is hidden behind its item.
        seedVault(original = 10)
        source.add(mediaRow(10, generation = 10))
        syncer.sync()
        db.tagDao().assign(listOf(10L), listOf(privateId, regularId))

        source.add(mediaRow(20, generation = 20))
        source.mounted[PRIMARY] = "v2"
        syncer.sync()

        assertEquals(emptySet<Long>(), tagIdsOf(20))
    }

    @Test
    fun `an original hidden by a partial grant is not a tag donor either`() = runTest {
        seedVault(original = 10)
        source.add(mediaRow(10, generation = 10), mediaRow(11, generation = 11))
        syncer.sync()
        db.tagDao().assign(listOf(10L), listOf(privateId))
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(11L)
        syncer.sync()
        assertEquals(false, dao.get(10)?.isAvailable)

        source.add(mediaRow(20, generation = 20))
        source.selected = setOf(11L, 20L)
        syncer.sync()

        assertEquals(emptySet<Long>(), tagIdsOf(20))
    }

    @Test
    fun `an ordinary private photo still carries its tags when dropped`() = runTest {
        val secret = db.tagDao().insert(TagEntity(name = "Secret", isPrivate = true))
        source.add(mediaRow(10, generation = 10))
        syncer.sync()
        db.tagDao().assign(listOf(10L), listOf(secret))
        source.remove(10)

        syncer.sync()

        assertNull(dao.get(10))
        assertEquals(setOf(secret), dao.carriedTags().map { it.tagId }.toSet())
        source.add(mediaRow(20, generation = 20))
        syncer.sync()
        assertEquals(setOf(secret), tagIdsOf(20))
    }

    @Test
    fun `a secured item's old original id carries like any ordinary row`() = runTest {
        // SECURED items forget the original id: a reused id is an ordinary photo again.
        val secret = db.tagDao().insert(TagEntity(name = "Secret", isPrivate = true))
        db.mediaDao().upsert(listOf(vaultMediaEntity(VAULT_ID)))
        db.vaultDao().insertItem(vaultItemEntity(VAULT_ID, VaultItemState.SECURED))
        source.add(mediaRow(10, generation = 10))
        syncer.sync()
        db.tagDao().assign(listOf(10L), listOf(secret))
        source.remove(10)

        syncer.sync()

        assertEquals(setOf(secret), dao.carriedTags().map { it.tagId }.toSet())
        assertNotNull(dao.get(VAULT_ID))
    }

    @Test
    fun `completeOriginalRemoval before the sync drops the original leaves nothing to carry`() =
        runTest {
            val tags = seedVault(original = 10)
            source.add(mediaRow(10, generation = 10))
            syncer.sync()
            db.tagDao().assign(listOf(10L), listOf(privateId, regularId))
            // MediaStore deleted the original (consent), the app finishes before the next sync.
            source.remove(10)

            db.vaultDao().completeOriginalRemoval(10)
            source.mounted[PRIMARY] = "v2"
            syncer.sync()

            assertNull(dao.get(10))
            assertEquals(emptyList<Any>(), dao.carriedTags())
            assertEquals(VaultItemState.SECURED, db.vaultDao().item(VAULT_ID)?.state)
            assertEquals(tags, tagIdsOf(VAULT_ID))
            // The restored copy is a new photo and stays public.
            source.add(mediaRow(20, generation = 20))
            syncer.sync()
            assertEquals(emptySet<Long>(), tagIdsOf(20))
        }

    @Test
    fun `a stale ENCRYPTED id with another fingerprint is an ordinary donor and recipient`() =
        runTest {
            // The item remembers original 10 as 1000:4000x3000; 10 now holds a different photo.
            seedVault(original = 10)
            val secret = db.tagDao().insert(TagEntity(name = "Secret", isPrivate = true))
            source.add(mediaRow(10, generation = 10, size = 2_000))
            syncer.sync()
            db.tagDao().assign(listOf(10L), listOf(secret))
            source.remove(10)

            syncer.sync()

            // It carries like any photo, and a look-alike inherits.
            assertEquals(setOf(secret), dao.carriedTags().map { it.tagId }.toSet())
            source.add(mediaRow(20, generation = 20, size = 2_000))
            syncer.sync()
            assertEquals(setOf(secret), tagIdsOf(20))
        }

    // --- d. refresh of an ENCRYPTED original under partial access

    @Test
    fun `refresh of a missing ENCRYPTED original under partial access only hides it`() = runTest {
        seedVault(original = 10)
        source.add(mediaRow(10, generation = 10))
        syncer.sync()
        db.tagDao().assign(listOf(10L), listOf(privateId))
        source.remove(10)
        access.current = MediaAccess.PARTIAL

        assertTrue(syncer.refresh(listOf(10L)))

        assertEquals(false, dao.get(10)?.isAvailable)
        assertEquals(emptyList<Any>(), dao.carriedTags())
        assertEquals(VaultItemState.ENCRYPTED, db.vaultDao().item(VAULT_ID)?.state)
        // Back to full access: now it is dropped, still carrying nothing.
        access.current = MediaAccess.FULL
        assertTrue(syncer.refresh(listOf(10L)))
        assertNull(dao.get(10))
        assertEquals(emptyList<Any>(), dao.carriedTags())
    }

    // --- helpers

    /** Tags, favorite and the row itself. */
    private data class Snapshot(val row: MediaEntity?, val tags: Set<Long>, val favorite: Boolean)

    private suspend fun vaultSnapshot() =
        Snapshot(dao.get(VAULT_ID), tagIdsOf(VAULT_ID), dao.isFavorite(VAULT_ID))

    /**
     * Inserts the vault row [VAULT_ID] with a regular and a private tag and a favorite, plus its
     * item when [original] is given (state ENCRYPTED). Returns the vault row's tag IDs.
     */
    private suspend fun seedVault(original: Long? = null): Set<Long> {
        db.mediaDao().upsert(listOf(vaultMediaEntity(VAULT_ID)))
        db.vaultDao().insertItem(
            vaultItemEntity(VAULT_ID, VaultItemState.ENCRYPTED, originalMediaId = original),
        )
        regularId = db.tagDao().insert(TagEntity(name = "Trip", isPrivate = false))
        privateId = db.tagDao().insert(TagEntity(name = "Ana", isPrivate = true))
        db.tagDao().assign(listOf(VAULT_ID), listOf(regularId, privateId))
        db.mediaDao().addFavorite(FavoriteEntity(mediaId = VAULT_ID, addedAt = 0))
        return setOf(regularId, privateId)
    }

    private suspend fun tagIdsOf(mediaId: Long): Set<Long> =
        db.tagDao().tagsOf(mediaId, includeRegular = true, includePrivate = true).first()
            .mapTo(HashSet()) { it.id }

    private companion object {
        const val VAULT_ID = -1L
        const val CARD = "1234-5678"
    }
}
