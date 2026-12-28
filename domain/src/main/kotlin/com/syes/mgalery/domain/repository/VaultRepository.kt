package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.VaultOverview
import kotlinx.coroutines.flow.Flow

interface VaultRepository {
    /**
     * Queues [mediaIds] (MediaStore ids) to be moved into the vault and returns how many NEW jobs
     * were queued: originals already queued or already in the vault are not counted.
     */
    suspend fun enqueueMoveIn(mediaIds: List<Long>): Int

    fun observeOverview(): Flow<VaultOverview>
}
