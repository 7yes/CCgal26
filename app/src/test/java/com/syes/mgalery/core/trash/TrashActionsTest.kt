package com.syes.mgalery.core.trash

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.testing.trashActions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrashActionsTest {

    private val trash = FakeTrashRepository()
    private val actions = trashActions(trash)

    @Test
    fun `an approved trash reports what moved, for undo`() = runTest {
        assertEquals(
            FakeConsentRequest(ConsentKind.TRASH, listOf(1L, 2L)),
            actions.moveToTrash(listOf(1L, 2L)),
        )

        assertEquals(TrashMessage.MovedToBin(listOf(1L, 2L)), actions.onResult(granted = true))
        assertEquals(true, trash.completed.single().second)
    }

    @Test
    fun `an approved restore reports how many came back`() = runTest {
        actions.restore(listOf(1L, 2L))

        assertEquals(TrashMessage.Restored(2), actions.onResult(granted = true))
    }

    @Test
    fun `an approved delete reports how many are gone`() = runTest {
        actions.deleteForever(listOf(3L))

        assertEquals(TrashMessage.Deleted(1), actions.onResult(granted = true))
    }

    @Test
    fun `a declined request reports Cancelled`() = runTest {
        actions.deleteForever(listOf(3L))

        assertEquals(TrashMessage.Cancelled, actions.onResult(granted = false))
        assertEquals(false, trash.completed.single().second)
    }

    @Test
    fun `a second request waits for the first result`() = runTest {
        actions.moveToTrash(listOf(1L))

        assertNull(actions.moveToTrash(listOf(2L)))
        actions.onResult(granted = true)
        assertNotNull(actions.moveToTrash(listOf(2L)))
    }

    @Test
    fun `a second request waits until the first is completed`() = runTest {
        val gate = CompletableDeferred<Unit>()
        trash.onComplete = { gate.await() }
        actions.moveToTrash(listOf(1L))
        val finishing = async { actions.onResult(granted = true) }
        runCurrent()

        assertNull(actions.moveToTrash(listOf(2L)))
        gate.complete(Unit)
        finishing.await()
        assertNotNull(actions.moveToTrash(listOf(2L)))
    }

    @Test
    fun `nothing to ask for leaves room for the next request`() = runTest {
        assertNull(actions.moveToTrash(emptyList()))

        assertNotNull(actions.moveToTrash(listOf(1L)))
    }

    @Test
    fun `a result with nothing in flight is ignored`() = runTest {
        assertNull(actions.onResult(granted = true))
    }
}
