package com.syes.mgalery.domain.usecase.trash

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Videos go through the bin exactly like photos: the use cases only ever see IDs. */
class VideoTrashUseCasesTest {

    private val repository = FakeTrashRepository()

    @Test
    fun `trash, restore and delete forever request the same consents for videos`() = runTest {
        val ids = listOf(1L, 2L)

        assertEquals(ConsentKind.TRASH, RequestMoveToTrash(repository)(ids)?.kind)
        assertEquals(ConsentKind.RESTORE, RequestRestore(repository)(ids)?.kind)
        assertEquals(ConsentKind.DELETE, RequestDeleteForever(repository)(ids)?.kind)
        assertEquals(ids, RequestDeleteForever(repository)(ids)?.mediaIds)
        assertNull(RequestMoveToTrash(repository)(emptyList()))
    }

    @Test
    fun `auto-empty only takes videos Veil trashed itself`() = runTest {
        repository.trashed.value = listOf(
            mediaItem(3, type = MediaType.Video, durationMs = 9_000),
            mediaItem(2, type = MediaType.Video, durationMs = 5_000),
            mediaItem(1),
        )
        repository.trashedByVeil += setOf(3L, 1L)

        val request = RequestAutoEmpty(repository)()

        assertEquals(ConsentKind.DELETE, request?.kind)
        assertEquals(listOf(3L, 1L), request?.mediaIds)
    }
}
