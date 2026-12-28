package com.syes.mgalery.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.testing.TestPager
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.vaultItemEntity
import com.syes.mgalery.data.testing.vaultMediaEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The life of an original whose encrypted copy exists: removal once MediaStore deleted it,
 * cancelling when the user refused, and what the grid shows meanwhile.
 */
@RunWith(RobolectricTestRunner::class)
class VaultOriginalLifecycleTest {

    private lateinit var db: VeilDatabase

    private val media get() = db.mediaDao()
    private val vault get() = db.vaultDao()
    private val tags get() = db.tagDao()

    @Before
    fun setUp() {
        db = inMemoryDatabase()
    }

    @After
    fun tearDown() = db.close()

    /** Original 10 with an ENCRYPTED copy -1, plus photos 11 and 12. */
    private suspend fun seed(state: VaultItemState = VaultItemState.ENCRYPTED) {
        media.upsert(
            listOf(
                mediaEntity(10, sortKey = 10_000),
                mediaEntity(11, sortKey = 11_000),
                mediaEntity(12, sortKey = 13_000),
                vaultMediaEntity(-1, sortKey = 12_000),
            ),
        )
        vault.insertItem(vaultItemEntity(-1, state, originalMediaId = 10))
    }

    private suspend fun tagIds(id: Long) =
        tags.tagsOf(id, includeRegular = true, includePrivate = true).first().map { it.id }.toSet()

    private suspend fun gridIds(): List<Long> {
        val page = TestPager(
            PagingConfig(pageSize = 50),
            media.paged(null, false, emptyList()),
        ).refresh()
        return (page as PagingSource.LoadResult.Page).data.map { it.media.id }
    }

    // --- 1. Atomic original removal

    @Test
    fun `completeOriginalRemoval deletes the original, forgets carried tags and secures`() =
        runTest {
            seed()
            val beach = tags.insert(TagEntity(name = "Beach", isPrivate = false))
            tags.assign(listOf(10), listOf(beach, 1))
            media.addFavorites(listOf(10), now = 1)
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO carried_tags (volumeName, fingerprint, tagId) " +
                    "VALUES ('external_primary', '1000:4000x3000', 1)",
            )
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO carried_tags (volumeName, fingerprint, tagId) " +
                    "VALUES ('external_primary', 'other', 1)",
            )

            vault.completeOriginalRemoval(10)

            assertNull(media.get(10))
            assertEquals(emptySet<Long>(), tagIds(10))
            assertFalse(media.isFavorite(10))
            assertEquals(listOf("other"), media.carriedTags().map { it.fingerprint })
            val item = vault.item(-1)!!
            assertEquals(VaultItemState.SECURED, item.state)
            assertNull(item.originalMediaId)
            assertNull(item.originalUri)
            assertNull(item.originalVolume)
            assertNull(item.originalFingerprint)
            assertNotNull(media.get(-1))
        }

    @Test
    fun `completeOriginalRemoval is idempotent and a no-op without an ENCRYPTED item`() = runTest {
        seed()

        vault.completeOriginalRemoval(10)
        vault.completeOriginalRemoval(10)
        vault.completeOriginalRemoval(11)
        vault.completeOriginalRemoval(999)

        assertNotNull(media.get(11))
        assertEquals(VaultItemState.SECURED, vault.item(-1)?.state)
    }

    @Test
    fun `completeOriginalRemoval leaves a photo that reused the id and still secures`() = runTest {
        // The original was deleted and MediaStore gave its id to another photo (other fingerprint).
        media.upsert(listOf(mediaEntity(10, size = 2_000), vaultMediaEntity(-1)))
        vault.insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 10))

        vault.completeOriginalRemoval(10)

        assertNotNull(media.get(10))
        assertEquals(VaultItemState.SECURED, vault.item(-1)?.state)
        assertNull(vault.item(-1)?.originalMediaId)
    }

    @Test
    fun `the original never shows twice around completeOriginalRemoval`() = runTest {
        seed()
        assertEquals(listOf(12L, -1L, 11L), gridIds())

        vault.completeOriginalRemoval(10)

        assertEquals(listOf(12L, -1L, 11L), gridIds())
    }

    @Test
    fun `updateItemState to SECURED cannot leave a stale original`() = runTest {
        seed()

        vault.updateItemState(-1, VaultItemState.SECURED)

        val item = vault.item(-1)!!
        assertEquals(VaultItemState.SECURED, item.state)
        assertNull(item.originalMediaId)
        assertNull(item.originalUri)
        assertNull(item.originalVolume)
        assertNull(item.originalFingerprint)
    }

    @Test
    fun `updateItemState to another state keeps the original`() = runTest {
        seed()

        vault.updateItemState(-1, VaultItemState.RESTORING)

        assertEquals(10L, vault.item(-1)?.originalMediaId)
    }

    @Test
    fun `a SECURED item never blocks enqueueing an original`() = runTest {
        media.upsert(listOf(mediaEntity(10), vaultMediaEntity(-1)))
        // Written directly, as a stale row would be: SECURED with an original id.
        vault.insertItem(vaultItemEntity(-1, VaultItemState.SECURED, originalMediaId = 10))

        val jobs = vault.enqueueMoveIn(listOf(VaultJobSeed(10, "f".repeat(32), "t".repeat(32))))

        assertEquals(listOf(10L), jobs.map { it.originalMediaId })
    }

    // --- 2. cancelEncrypted (the user refused the original's deletion)

    @Test
    fun `cancelEncrypted copies the vault row's tags and favorite back and drops the copy`() =
        runTest {
            seed()
            val beach = tags.insert(TagEntity(name = "Beach", isPrivate = false))
            val stale = tags.insert(TagEntity(name = "Stale", isPrivate = false))
            // The vault row's CURRENT tags: Beach only (the private tag was removed), favorite.
            tags.assign(listOf(-1), listOf(beach))
            media.addFavorites(listOf(-1), now = 3)
            // The still-present original keeps its old tags: they are replaced.
            tags.assign(listOf(10), listOf(1, stale))
            assertFalse(media.isVisible(10, emptyList()))

            val result = vault.cancelEncrypted(-1)

            assertEquals(
                CancelResult(
                    true,
                    fileName = "f1".padEnd(32, '0'),
                    thumbName = "t1".padEnd(32, '0'),
                ),
                result,
            )
            assertEquals(setOf(beach), tagIds(10))
            assertTrue(media.isFavorite(10))
            assertNull(media.get(-1))
            assertNull(vault.item(-1))
            assertEquals(emptySet<Long>(), tagIds(-1))
            // A normal photo again, with the vault row's tags.
            assertTrue(media.isVisible(10, emptyList()))
            assertEquals(listOf(12L, 11L, 10L), gridIds())
        }

    @Test
    fun `cancelEncrypted copies private tags too and clears a stale favorite`() = runTest {
        seed()
        tags.assign(listOf(-1), listOf(1))
        media.addFavorites(listOf(10), now = 1)

        val result = vault.cancelEncrypted(-1)

        assertTrue(result.applied)
        assertEquals(setOf(1L), tagIds(10))
        assertFalse(media.isFavorite(10))
        // Private again: hidden unless revealed.
        assertFalse(media.isVisible(10, emptyList()))
        assertTrue(media.isVisible(10, listOf(1)))
    }

    @Test
    fun `cancelEncrypted is not applicable when the original is gone`() = runTest {
        seed()
        media.delete(listOf(10))

        val result = vault.cancelEncrypted(-1)

        assertEquals(CancelResult.NOT_APPLICABLE, result)
        assertNotNull(media.get(-1))
        assertEquals(VaultItemState.ENCRYPTED, vault.item(-1)?.state)
    }

    @Test
    fun `cancelEncrypted is not applicable when the id belongs to another photo`() = runTest {
        media.upsert(listOf(mediaEntity(10, size = 2_000), vaultMediaEntity(-1)))
        vault.insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 10))
        tags.assign(listOf(10), listOf(1))

        assertEquals(CancelResult.NOT_APPLICABLE, vault.cancelEncrypted(-1))

        assertNotNull(media.get(-1))
        assertEquals(setOf(1L), tagIds(10))
    }

    @Test
    fun `cancelEncrypted is not applicable for SECURED, RESTORING and unknown items`() = runTest {
        seed(VaultItemState.RESTORING)
        assertEquals(CancelResult.NOT_APPLICABLE, vault.cancelEncrypted(-1))
        vault.updateItemState(-1, VaultItemState.SECURED)
        assertEquals(CancelResult.NOT_APPLICABLE, vault.cancelEncrypted(-1))
        assertEquals(CancelResult.NOT_APPLICABLE, vault.cancelEncrypted(-77))
        assertNotNull(media.get(-1))
        assertNotNull(vault.item(-1))
    }

    // --- beginRestore / finishRestore (updateItemState is internal: these are the entry points)

    @Test
    fun `beginRestore of an ENCRYPTED item with its original present says use cancel`() = runTest {
        seed()
        val before = gridIds()

        assertEquals(RestoreStart.USE_CANCEL, vault.beginRestore(-1))

        assertEquals(VaultItemState.ENCRYPTED, vault.item(-1)?.state)
        assertEquals(10L, vault.item(-1)?.originalMediaId)
        assertFalse(media.isVisible(10, emptyList()))
        assertEquals(before, gridIds())
    }

    @Test
    fun `beginRestore starts a SECURED item`() = runTest {
        seed(VaultItemState.SECURED)
        vault.updateItemState(-1, VaultItemState.SECURED)

        assertEquals(RestoreStart.STARTED, vault.beginRestore(-1))

        assertEquals(VaultItemState.RESTORING, vault.item(-1)?.state)
    }

    @Test
    fun `beginRestore starts an ENCRYPTED item whose original is gone or another photo`() =
        runTest {
            media.upsert(
                listOf(vaultMediaEntity(-1), vaultMediaEntity(-2), mediaEntity(20, size = 2_000)),
            )
            vault.insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 10))
            vault.insertItem(vaultItemEntity(-2, VaultItemState.ENCRYPTED, originalMediaId = 20))

            assertEquals(RestoreStart.STARTED, vault.beginRestore(-1))
            assertEquals(RestoreStart.STARTED, vault.beginRestore(-2))

            assertEquals(VaultItemState.RESTORING, vault.item(-1)?.state)
            assertEquals(VaultItemState.RESTORING, vault.item(-2)?.state)
        }

    @Test
    fun `beginRestore is idempotent and unknown items are not eligible`() = runTest {
        seed(VaultItemState.RESTORING)

        assertEquals(RestoreStart.ALREADY_RESTORING, vault.beginRestore(-1))
        assertEquals(RestoreStart.ALREADY_RESTORING, vault.beginRestore(-1))
        assertEquals(VaultItemState.RESTORING, vault.item(-1)?.state)
        assertEquals(RestoreStart.NOT_ELIGIBLE, vault.beginRestore(-99))
        assertEquals(RestoreStart.NOT_ELIGIBLE, vault.beginRestore(10))
    }

    @Test
    fun `finishRestore moves regular tags and favorite, never private tags, and cleans up`() =
        runTest {
            // Vault row -1 (SECURED, restoring) and the freshly synced new photo 30.
            media.upsert(listOf(vaultMediaEntity(-1), mediaEntity(30)))
            vault.insertItem(vaultItemEntity(-1, VaultItemState.RESTORING))
            val beach = tags.insert(TagEntity(name = "Beach", isPrivate = false))
            tags.assign(listOf(-1), listOf(beach, 1))
            media.addFavorites(listOf(-1), now = 2)
            // The sync already gave the new photo a private tag by fingerprint, and it carries one.
            tags.assign(listOf(30), listOf(1))
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO carried_tags (volumeName, fingerprint, tagId) " +
                    "VALUES ('external_primary', '1000:4000x3000', 1)",
            )

            val result = vault.finishRestore(-1, 30)

            assertEquals(
                CancelResult(
                    true,
                    fileName = "f1".padEnd(32, '0'),
                    thumbName = "t1".padEnd(32, '0'),
                ),
                result,
            )
            assertEquals(setOf(beach), tagIds(30))
            assertTrue(media.isFavorite(30))
            assertEquals(emptyList<CarriedTagEntity>(), media.carriedTags())
            assertNull(media.get(-1))
            assertNull(vault.item(-1))
        }

    @Test
    fun `finishRestore is not applicable unless the item is RESTORING and the new row exists`() =
        runTest {
            media.upsert(listOf(vaultMediaEntity(-1), mediaEntity(30)))
            vault.insertItem(vaultItemEntity(-1, VaultItemState.SECURED))

            assertEquals(CancelResult.NOT_APPLICABLE, vault.finishRestore(-1, 30))
            vault.updateItemState(-1, VaultItemState.RESTORING)
            assertEquals(CancelResult.NOT_APPLICABLE, vault.finishRestore(-1, 31))
            assertEquals(CancelResult.NOT_APPLICABLE, vault.finishRestore(-1, -1))
            assertEquals(CancelResult.NOT_APPLICABLE, vault.finishRestore(-9, 30))
            assertNotNull(media.get(-1))
            assertNotNull(vault.item(-1))
        }

    // --- 3. A stale original id never hides an unrelated photo

    @Test
    fun `an ENCRYPTED item whose id now holds another photo hides nothing`() = runTest {
        media.upsert(listOf(mediaEntity(10, size = 2_000), vaultMediaEntity(-1)))
        vault.insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 10))

        assertTrue(media.isVisible(10, emptyList()))
        assertEquals(setOf(10L, -1L), media.visibleIds(listOf(10, -1), emptyList()).toSet())
        assertEquals(1, media.folders(emptyList()).first().count { it.bucketId == 1L })
        assertEquals(2, media.collection(false, emptyList()).first().count)
    }

    // --- 9. Grid queries hide an ENCRYPTED original and agree with the positions

    @Test
    fun `paged hides the original and positions match the grid`() = runTest {
        seed()

        val ids = gridIds()

        assertEquals(listOf(12L, -1L, 11L), ids)
        for ((index, id) in ids.withIndex()) {
            val row = media.get(id)!!
            assertEquals(
                index,
                media.countBefore(null, false, row.sortKey, row.id, emptyList()),
            )
        }
    }

    @Test
    fun `pagedTagged hides the original and positions match`() = runTest {
        seed()
        val beach = tags.insert(TagEntity(name = "Beach", isPrivate = false))
        tags.assign(listOf(10, 11, 12, -1), listOf(beach))

        val page = TestPager(
            PagingConfig(pageSize = 50),
            media.pagedTagged(listOf(beach), 1, emptyList()),
        ).refresh() as PagingSource.LoadResult.Page
        val ids = page.data.map { it.media.id }

        assertEquals(listOf(12L, -1L, 11L), ids)
        for ((index, id) in ids.withIndex()) {
            val row = media.get(id)!!
            assertEquals(
                index,
                media.countBeforeTagged(listOf(beach), 1, row.sortKey, row.id, emptyList()),
            )
        }
    }

    @Test
    fun `pagedPrivate hides the original and positions match`() = runTest {
        seed()
        tags.assign(listOf(10, 11, 12, -1), listOf(1))

        val page = TestPager(
            PagingConfig(pageSize = 50),
            media.pagedPrivate(null),
        ).refresh() as PagingSource.LoadResult.Page
        val ids = page.data.map { it.media.id }

        assertEquals(listOf(12L, -1L, 11L), ids)
        for ((index, id) in ids.withIndex()) {
            val row = media.get(id)!!
            assertEquals(index, media.countBeforePrivate(null, row.sortKey, row.id))
        }
    }

    // --- 5. The bin never takes vault rows

    @Test
    fun `trashable excludes vault rows`() = runTest {
        seed()

        val ids = db.trashDao().trashable(listOf(-1, 10, 11)).map { it.id }.toSet()

        // Vault rows are deleted for good by the vault, never binned. An ENCRYPTED original is
        // hidden from every grid, so no selection reaches it; the query itself does not filter it.
        assertEquals(setOf(10L, 11L), ids)
    }

    @Test
    fun `a trashed ENCRYPTED original is still listed by the bin queries`() = runTest {
        media.upsert(
            listOf(
                mediaEntity(10, isTrashed = true),
                vaultMediaEntity(-1),
            ),
        )
        vault.insertItem(vaultItemEntity(-1, VaultItemState.ENCRYPTED, originalMediaId = 10))

        // Documented: the bin shows what MediaStore trashed, whatever the vault holds. The vault
        // row is never in the bin.
        assertEquals(listOf(10L), db.trashDao().inBin(listOf(10, -1)).map { it.id })
        assertEquals(emptyList<Long>(), db.trashDao().trashable(listOf(-1)).map { it.id })
    }

    // --- RESTORING with the original still present

    @Test
    fun `RESTORING shows the original again as an ordinary photo`() = runTest {
        // Documented behavior: once the move-out starts, the original (if it still exists, which
        // happens only when the deletion was never done) is visible again next to the vault row.
        seed(VaultItemState.RESTORING)

        assertEquals(listOf(12L, -1L, 11L, 10L), gridIds())
    }
}
