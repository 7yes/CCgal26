package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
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

    override suspend fun enqueueMoveIn(mediaIds: List<Long>): Int {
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
