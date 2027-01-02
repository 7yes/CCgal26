package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.model.ShareItem
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class GetShareItemsTest {

    @Test
    fun `returns the uris of the items asked for that still exist`() = runTest {
        val repository = FakeMediaRepository().apply {
            items.value = listOf(mediaItem(1), mediaItem(2), mediaItem(3))
        }

        assertEquals(
            listOf(
                ShareItem(mediaItem(1).uri, "image/jpeg"),
                ShareItem(mediaItem(3).uri, "image/jpeg"),
            ),
            GetShareItems(repository, revealedTags())(listOf(1L, 3L, 99L)),
        )
    }

    @Test
    fun `each item carries its own mime type`() = runTest {
        val repository = FakeMediaRepository().apply {
            items.value = listOf(mediaItem(1), mediaItem(2, type = MediaType.Video))
        }

        assertEquals(
            listOf("image/jpeg", "video/mp4"),
            GetShareItems(repository, revealedTags())(listOf(1L, 2L)).map { it.mimeType },
        )
    }
}
