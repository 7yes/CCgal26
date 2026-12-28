package com.syes.mgalery.domain.testing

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

    override suspend fun enqueueMoveIn(mediaIds: List<Long>): Int {
        calls += mediaIds
        val fresh = mediaIds.filter { it !in enqueued }.distinct()
        enqueued += fresh
        return fresh.size
    }

    override fun observeOverview(): Flow<VaultOverview> = overview
}
