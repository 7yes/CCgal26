package com.syes.mgalery.data.media

import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import androidx.paging.PagingSource
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "Allow all" flips hidden rows to available: an open timeline must pick them up. */
@RunWith(RobolectricTestRunner::class)
class AvailabilityInvalidationTest {

    private lateinit var db: VeilDatabase
    private val source = FakeMediaStoreSource()
    private val access = FakeMediaAccessRepository()

    @Before
    fun setUp() {
        db = inMemoryDatabase()
    }

    @After
    fun tearDown() = db.close()

    private fun syncer() = MediaSyncer(
        source,
        db.mediaDao(),
        InMemorySyncStateStore(),
        access,
        db.trashDao(),
    )

    private suspend fun PagingSource<Int, *>.loadAll(): Int {
        val result = load(PagingSource.LoadParams.Refresh(null, 60, true))
        return (result as PagingSource.LoadResult.Page).data.size
    }

    /** Four indexed rows, then a partial grant that hides all but row 1. */
    private suspend fun indexThenGoPartial(syncer: MediaSyncer) {
        source.add(mediaRow(1), mediaRow(2), mediaRow(3), mediaRow(4))
        syncer.sync()
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(1)
        syncer.sync()
    }

    private suspend fun allowAll(syncer: MediaSyncer) {
        access.current = MediaAccess.FULL
        source.selected = null
        syncer.sync()
    }

    @Test
    fun `full access after partial invalidates an open timeline source`() = runBlocking {
        val syncer = syncer()
        indexThenGoPartial(syncer)
        val pagingSource = db.mediaDao().paged(null, false, emptyList(), null)
        var invalidated = false
        pagingSource.registerInvalidatedCallback { invalidated = true }
        assertEquals(1, pagingSource.loadAll())

        allowAll(syncer)

        val deadline = System.currentTimeMillis() + 3_000
        while (!invalidated && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertTrue("the source was not invalidated", invalidated)
        assertEquals(4, db.mediaDao().paged(null, false, emptyList(), null).loadAll())
    }

    @Test
    fun `a live timeline shows rows that Allow all makes available`() = runBlocking {
        val syncer = syncer()
        indexThenGoPartial(syncer)
        val repository = RoomMediaRepository(
            db.mediaDao(),
            syncer,
            source,
            MediaDetailsReader(ApplicationProvider.getApplicationContext()),
            FakeVaultContentReader(),
        )
        val presenter = object : PagingDataPresenter<MediaItem>(Dispatchers.Unconfined) {
            override suspend fun presentPagingDataEvent(event: PagingDataEvent<MediaItem>) = Unit
        }
        val job = launch(Dispatchers.Default) {
            repository.pagedMedia(MediaFilter.All, emptySet()).collectLatest {
                presenter.collectFrom(it)
            }
        }
        awaitSize(presenter, 1)

        allowAll(syncer)

        awaitSize(presenter, 4)
        job.cancel()
    }

    private fun awaitSize(presenter: PagingDataPresenter<MediaItem>, expected: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (presenter.size != expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(25)
        }
        assertEquals(expected, presenter.size)
    }
}
