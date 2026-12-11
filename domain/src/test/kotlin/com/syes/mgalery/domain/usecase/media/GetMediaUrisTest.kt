package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class GetMediaUrisTest {

    @Test
    fun `returns the uris of the pictures asked for that still exist`() = runTest {
        val repository = FakeMediaRepository().apply {
            items.value = listOf(mediaItem(1), mediaItem(2), mediaItem(3))
        }

        assertEquals(
            listOf(mediaItem(1).uri, mediaItem(3).uri),
            GetMediaUris(repository, revealedTags())(listOf(1L, 3L, 99L)),
        )
    }
}
