package com.syes.mgalery.domain.usecase.tag

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.repository.RevealSelectionRepository
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.FakeVaultRepository
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Plan §5.6: the tag use cases drive the vault through the coordinator. */
@OptIn(ExperimentalCoroutinesApi::class)
class TagVaultTriggersTest {

    private val tags = FakeTagRepository()
    private val vault = FakeVaultRepository()
    private val coordinator = VaultCoordinator(vault, tags)
    private val assignTags = AssignTags(tags, coordinator)
    private val removeTags = RemoveTags(tags, coordinator)
    private val deleteTag = DeleteTag(tags, FakeRevealSelectionRepository(), coordinator)
    private val ana = tags.add("Ana", isPrivate = true)
    private val beach = tags.add("Beach", isPrivate = false)

    // --- AssignTags

    @Test
    fun `the first private tag queues the move-in after the tag is written`() = runTest {
        var assignedWhenQueued = false
        vault.onEnqueue = { assignedWhenQueued = (1L to ana.id) in tags.assignments.value }

        assignTags(listOf(1L, 2L), listOf(ana.id))

        assertEquals(listOf(1L, 2L), vault.enqueued)
        assertTrue(assignedWhenQueued)
    }

    @Test
    fun `the built-in Private tag moves pictures in too`() = runTest {
        assignTags(listOf(7L), listOf(Tag.PRIVATE_ID))

        assertEquals(listOf(7L), vault.enqueued)
    }

    @Test
    fun `a regular tag never touches the vault`() = runTest {
        assignTags(listOf(1L), listOf(beach.id))

        assertTrue(vault.calls.isEmpty())
        assertEquals(0, vault.reconcileCalls)
    }

    @Test
    fun `pictures that were already private are not queued by a second private tag`() = runTest {
        vault.alreadyPrivate += 1
        val house = tags.add("House", isPrivate = true)

        assignTags(listOf(1L, 2L), listOf(house.id))

        assertEquals(listOf(2L), vault.enqueued)
    }

    @Test
    fun `a failing queue keeps the tag assigned and does not throw`() = runTest {
        vault.enqueueFailure = IOException("disk")

        assignTags(listOf(1L), listOf(ana.id))

        assertEquals(setOf(1L to ana.id), tags.assignments.value)
    }

    @Test
    fun `assigning nothing does nothing`() = runTest {
        assignTags(emptyList(), listOf(ana.id))
        assignTags(listOf(1L), emptyList())

        assertTrue(vault.withoutPrivateTagCalls.isEmpty())
        assertTrue(tags.assignments.value.isEmpty())
    }

    // --- RemoveTags

    @Test
    fun `removing tags reconciles after the write`() = runTest {
        assignTags(listOf(-3L), listOf(ana.id))
        var removedWhenReconciled = false
        vault.onReconcile = { removedWhenReconciled = (-3L to ana.id) !in tags.assignments.value }

        removeTags(listOf(-3L), listOf(ana.id))

        assertEquals(1, vault.reconcileCalls)
        assertTrue(removedWhenReconciled)
    }

    @Test
    fun `removing nothing does not reconcile`() = runTest {
        removeTags(emptyList(), listOf(ana.id))
        removeTags(listOf(1L), emptyList())

        assertEquals(0, vault.reconcileCalls)
    }

    @Test
    fun `a failing reconcile does not fail the removal`() = runTest {
        assignTags(listOf(1L), listOf(beach.id))
        vault.onReconcile = { throw IOException("disk") }

        removeTags(listOf(1L), listOf(beach.id))

        assertTrue(tags.assignments.value.isEmpty())
    }

    // --- DeleteTag

    @Test
    fun `deleting a tag reconciles after it is gone`() = runTest {
        var goneWhenReconciled = false
        vault.onReconcile = { goneWhenReconciled = tags.tagsState.value.none { it.id == ana.id } }

        assertTrue(deleteTag(ana.id))

        assertEquals(1, vault.reconcileCalls)
        assertTrue(goneWhenReconciled)
    }

    @Test
    fun `a failing reveal selection cannot skip the reconcile`() = runTest {
        val failing = object : RevealSelectionRepository by FakeRevealSelectionRepository() {
            override suspend fun setRevealed(tagId: Long, revealed: Boolean) =
                throw IOException("datastore")
        }

        try {
            DeleteTag(tags, failing, coordinator)(ana.id)
            fail("the failure should reach the caller")
        } catch (_: IOException) {
            // expected
        }

        assertEquals(1, vault.reconcileCalls)
    }

    // --- Cancellation: closing a screen right after the write must not drop the trigger

    @Test
    fun `a cancelled assign still queues the move-in`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val slow = object : TagRepository by tags {
            override suspend fun assign(mediaIds: List<Long>, tagIds: List<Long>) {
                gate.await()
                tags.assign(mediaIds, tagIds)
            }
        }
        val job = launch { AssignTags(slow, coordinator)(listOf(1L), listOf(ana.id)) }
        runCurrent()

        job.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(1L), vault.enqueued)
        assertEquals(setOf(1L to ana.id), tags.assignments.value)
    }

    @Test
    fun `a cancelled removal still reconciles`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val slow = object : TagRepository by tags {
            override suspend fun remove(mediaIds: List<Long>, tagIds: List<Long>) {
                gate.await()
                tags.remove(mediaIds, tagIds)
            }
        }
        val job = launch { RemoveTags(slow, coordinator)(listOf(-1L), listOf(ana.id)) }
        runCurrent()

        job.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, vault.reconcileCalls)
    }

    @Test
    fun `a cancelled tag delete still reconciles`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val slow = object : TagRepository by tags {
            override suspend fun delete(tagId: Long): Boolean {
                gate.await()
                return tags.delete(tagId)
            }
        }
        val job = launch {
            DeleteTag(slow, FakeRevealSelectionRepository(), coordinator)(ana.id)
        }
        runCurrent()

        job.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, vault.reconcileCalls)
    }

    @Test
    fun `a refused delete does not reconcile`() = runTest {
        assertEquals(false, deleteTag(Tag.PRIVATE_ID))

        assertEquals(0, vault.reconcileCalls)
    }
}
