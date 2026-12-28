package com.syes.mgalery.domain.usecase.vault

import com.syes.mgalery.domain.model.VaultOverview
import com.syes.mgalery.domain.repository.VaultRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

/**
 * Queues originals to move into the vault; returns how many new jobs were queued. Non-positive ids
 * (vault rows, invalid) and repeats are dropped, and nothing is asked of the repository when none
 * is left.
 */
class EnqueueVaultMoveIn @Inject constructor(private val repository: VaultRepository) {
    suspend operator fun invoke(mediaIds: List<Long>): Int {
        val ids = mediaIds.filter { it > 0 }.distinct()
        return if (ids.isEmpty()) 0 else repository.enqueueMoveIn(ids)
    }
}

class ObserveVaultOverview @Inject constructor(private val repository: VaultRepository) {
    operator fun invoke(): Flow<VaultOverview> = repository.observeOverview()
}
