package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.VaultDeleteOutcome
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import com.syes.mgalery.domain.model.VaultOverview
import com.syes.mgalery.domain.repository.VaultRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

class FakeVaultRepository(initial: VaultOverview = VaultOverview.EMPTY) : VaultRepository {
    val overview = MutableStateFlow(initial)

    /** Ids that got a job, in order; one entry per call batch. */
    val enqueued = mutableListOf<Long>()

    /** Every call's argument, as received. */
    val calls = mutableListOf<List<Long>>()

    /** What [requestOriginalsDelete] answers; null means nothing to delete. */
    var originalsRequest: ConsentRequest? = null

    var originalsRequestCalls = 0
        private set

    /** Every [completeOriginalsDelete] call, in order. */
    val originalsCompleted = mutableListOf<Pair<ConsentRequest, Boolean>>()

    /**
     * What completing answers; by default a granted request secures every id it names, which also
     * lowers `awaitingOriginalDelete` of [overview].
     */
    var secureOnComplete: (ConsentRequest, Boolean) -> Int = { request, granted ->
        if (granted) request.mediaIds.size else 0
    }

    /** When set, [enqueueMoveIn] throws it (a failing database). */
    var enqueueFailure: Exception? = null

    /** Runs at the start of [enqueueMoveIn] (e.g. to observe what is stored by then). */
    var onEnqueue: suspend () -> Unit = {}

    override suspend fun enqueueMoveIn(mediaIds: List<Long>): Int {
        onEnqueue()
        enqueueFailure?.let { throw it }
        calls += mediaIds
        val fresh = mediaIds.filter { it !in enqueued }.distinct()
        enqueued += fresh
        return fresh.size
    }

    /** Ids that were restored (queued for move-out), in order. */
    val movedOut = mutableListOf<Long>()

    /** Every [enqueueMoveOut] argument, as received. */
    val moveOutCalls = mutableListOf<List<Long>>()

    /** Ids [enqueueMoveOut] defers (their original deletion is in flight). */
    var deferredIds: Set<Long> = emptySet()

    override suspend fun enqueueMoveOut(vaultIds: List<Long>): VaultMoveOutOutcome {
        moveOutCalls += vaultIds
        val distinct = vaultIds.distinct()
        val fresh = distinct.filter { it !in movedOut && it !in deferredIds }
        movedOut += fresh
        return VaultMoveOutOutcome(fresh.size, distinct.count { it in deferredIds })
    }

    /** What [secureVanishedOriginals] answers; it lowers `awaitingOriginalDelete` by that much. */
    var vanishedToSecure = 0
    var secureVanishedCalls = 0
        private set

    override suspend fun secureVanishedOriginals(): Int {
        secureVanishedCalls++
        val secured = vanishedToSecure
        if (secured > 0) {
            overview.value = overview.value.let {
                it.copy(awaitingOriginalDelete = maxOf(0, it.awaitingOriginalDelete - secured))
            }
            vanishedToSecure = 0
        }
        return secured
    }

    /** Positive ids that already carry a private tag (what [withoutPrivateTag] leaves out). */
    val alreadyPrivate = mutableSetOf<Long>()

    /** Every [withoutPrivateTag] argument, as received. */
    val withoutPrivateTagCalls = mutableListOf<List<Long>>()

    override suspend fun withoutPrivateTag(mediaIds: List<Long>): List<Long> {
        withoutPrivateTagCalls += mediaIds
        return mediaIds.filter { it > 0 && it !in alreadyPrivate }.distinct()
    }

    /** What the next [reconcile] answers. */
    var reconcileOutcome = VaultMoveOutOutcome(0)

    /** What [reconcile] does besides answering (e.g. fail, or record a call order). */
    var onReconcile: suspend () -> Unit = {}

    var reconcileCalls = 0
        private set

    override suspend fun reconcile(): VaultMoveOutOutcome {
        reconcileCalls++
        onReconcile()
        return reconcileOutcome
    }

    /** What [restoredIfTagDeleted] answers, by tag id. */
    val restoredByTag = mutableMapOf<Long, Int>()

    override suspend fun restoredIfTagDeleted(tagId: Long): Int = restoredByTag[tagId] ?: 0

    var retryCalls = 0
        private set

    /** What [retryStalledRestores] answers. */
    var retryOutcome = VaultMoveOutOutcome(0)

    override suspend fun retryStalledRestores(): VaultMoveOutOutcome {
        retryCalls++
        return retryOutcome
    }

    /** Every [deleteItems] argument, as received. */
    val deleteCalls = mutableListOf<List<Long>>()

    /** Ids that were deleted for good, in order. */
    val deleted = mutableListOf<Long>()

    /** Ids [deleteItems] refuses (in flight). */
    var busyIds: Set<Long> = emptySet()

    /** When true the vault gate is closed: nothing is deleted. */
    var locked = false

    /** Ids whose deletion fails unexpectedly. */
    var failingIds: Set<Long> = emptySet()

    /** Runs at the start of [deleteItems] (e.g. to suspend, or to act while it is awaited). */
    var onDelete: suspend () -> Unit = {}

    override suspend fun deleteItems(vaultIds: List<Long>): VaultDeleteOutcome {
        deleteCalls += vaultIds
        onDelete()
        if (locked) return VaultDeleteOutcome.LOCKED
        val distinct = vaultIds.distinct()
        val fresh = distinct.filter { it !in busyIds && it !in failingIds && it !in deleted }
        deleted += fresh
        return VaultDeleteOutcome(
            deleted = fresh.size,
            busy = distinct.count { it in busyIds },
            failed = distinct.count { it in failingIds },
        )
    }

    var resumeCalls = 0
        private set

    override suspend fun resumePending() {
        resumeCalls++
    }

    override fun observeOverview(): Flow<VaultOverview> = overview

    override suspend fun requestOriginalsDelete(): ConsentRequest? {
        originalsRequestCalls++
        return originalsRequest
    }

    override suspend fun completeOriginalsDelete(request: ConsentRequest, granted: Boolean): Int {
        originalsCompleted += request to granted
        val secured = secureOnComplete(request, granted)
        if (secured > 0) {
            overview.value = overview.value.let {
                it.copy(awaitingOriginalDelete = maxOf(0, it.awaitingOriginalDelete - secured))
            }
        }
        return secured
    }
}

fun fakeVaultOriginalsRequest(vararg ids: Long): ConsentRequest =
    FakeConsentRequest(ConsentKind.VAULT_ORIGINALS, ids.toList())
