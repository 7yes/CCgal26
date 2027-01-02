package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.model.ShareItem
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class GetPrivateShareItemsTest {
    private val repository = FakeMediaRepository().apply {
        items.value =
            listOf(mediaItem(3), mediaItem(2), mediaItem(-1, isVault = true), mediaItem(1))
        mediaTags[3] = setOf(10L)
        mediaTags[2] = setOf(20L)
        privateTagIds += 10L
    }

    @Test
    fun `returns the private and vault items among the ids, revealed or not`() = runTest {
        assertEquals(
            listOf(
                ShareItem(mediaItem(3).uri, "image/jpeg"),
                ShareItem(mediaItem(-1, isVault = true).uri, "image/jpeg"),
            ),
            GetPrivateShareItems(repository)(listOf(1L, 2L, 3L, -1L, 99L)),
        )
    }

    @Test
    fun `nothing asked is nothing returned`() = runTest {
        assertEquals(emptyList<ShareItem>(), GetPrivateShareItems(repository)(emptyList()))
    }
}
