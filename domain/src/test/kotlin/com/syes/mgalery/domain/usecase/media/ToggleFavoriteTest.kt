package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ToggleFavoriteTest {

    @Test
    fun `favorites every picture unless all of them already are`() = runTest {
        val repository = FakeMediaRepository().apply {
            items.value = listOf(mediaItem(1, isFavorite = true), mediaItem(2))
        }
        val toggle = ToggleFavorite(repository)

        toggle(listOf(1L, 2L))
        assertEquals(listOf(true, true), repository.items.value.map { it.isFavorite })

        toggle(listOf(1L, 2L))
        assertEquals(listOf(false, false), repository.items.value.map { it.isFavorite })
    }

    @Test
    fun `videos toggle like photos`() = runTest {
        val repository = FakeMediaRepository().apply {
            items.value = listOf(
                mediaItem(1, type = MediaType.Video, durationMs = 9_000),
                mediaItem(2),
            )
        }
        val toggle = ToggleFavorite(repository)

        toggle(listOf(1L, 2L))
        assertEquals(listOf(true, true), repository.items.value.map { it.isFavorite })
        assertEquals(MediaType.Video, repository.items.value.first().type)

        toggle(listOf(1L))
        assertEquals(listOf(false, true), repository.items.value.map { it.isFavorite })
    }
}
