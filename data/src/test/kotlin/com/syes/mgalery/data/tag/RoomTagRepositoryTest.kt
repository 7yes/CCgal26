package com.syes.mgalery.data.tag

import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomTagRepositoryTest {

    private lateinit var db: VeilDatabase
    private lateinit var repository: RoomTagRepository

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        repository = RoomTagRepository(db.tagDao())
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `create returns the tag, or null when the name is taken`() = runTest {
        val beach = repository.create("Beach", isPrivate = false)

        assertEquals("Beach", beach?.name)
        assertNull(repository.create("beach", isPrivate = false))
    }

    @Test
    fun `rename refuses taken names and the built-in tag`() = runTest {
        val beach = checkNotNull(repository.create("Beach", isPrivate = false))
        repository.create("City", isPrivate = false)

        assertFalse(repository.rename(beach.id, "CITY"))
        assertTrue(repository.rename(beach.id, "Sea"))
        assertFalse(repository.rename(Tag.PRIVATE_ID, "Secret"))
    }

    @Test
    fun `delete refuses the built-in tag`() = runTest {
        val beach = checkNotNull(repository.create("Beach", isPrivate = false))

        assertFalse(repository.delete(Tag.PRIVATE_ID))
        assertTrue(repository.delete(beach.id))
    }

    @Test
    fun `the regular scope hides private tags and counts follow assignments`() = runTest {
        db.mediaDao().upsert(listOf(mediaEntity(1), mediaEntity(2)))
        val beach = checkNotNull(repository.create("Beach", isPrivate = false))

        repository.assign(listOf(1, 2), listOf(beach.id))

        assertEquals(
            listOf(TagWithCount(beach, count = 2)),
            repository.tagsWithCounts(TagScope.REGULAR).first(),
        )
        assertEquals(mapOf(beach.id to 2), repository.tagCounts(listOf(1, 2)).first())
        assertEquals(listOf(beach), repository.tagsOf(1, TagScope.REGULAR).first())
    }
}
