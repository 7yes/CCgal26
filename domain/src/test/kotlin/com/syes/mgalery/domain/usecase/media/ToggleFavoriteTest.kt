package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToggleFavoriteTest {

    @Test
    fun `flips the favorite flag of the given picture`() = runTest {
        val repository = FakeMediaRepository().apply { items.value = listOf(mediaItem(1)) }
        val toggle = ToggleFavorite(repository)

        toggle(repository.items.value.single())
        assertTrue(repository.items.value.single().isFavorite)

        toggle(repository.items.value.single())
        assertFalse(repository.items.value.single().isFavorite)
    }
}
