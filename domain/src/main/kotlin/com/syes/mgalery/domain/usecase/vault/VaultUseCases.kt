package com.syes.mgalery.domain.usecase.vault

import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.VaultDeleteOutcome
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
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

/**
 * Brings vault items back into the gallery; returns how many were handled. Ids that are not vault
 * ids (zero or positive) and repeats are dropped, and nothing is asked of the repository when none
 * is left.
 */
class EnqueueVaultMoveOut @Inject constructor(private val repository: VaultRepository) {
    suspend operator fun invoke(vaultIds: List<Long>): VaultMoveOutOutcome {
        val ids = vaultIds.filter { it < 0 }.distinct()
        return if (ids.isEmpty()) VaultMoveOutOutcome(0) else repository.enqueueMoveOut(ids)
    }
}

/**
 * Deletes vault items for good (no bin, no undo: the caller asks the user first). Ids that are not
 * vault ids (zero or positive) and repeats are dropped, and nothing is asked of the repository when
 * none is left: the bin's items are never touched from here.
 */
class DeleteVaultItems @Inject constructor(private val repository: VaultRepository) {
    suspend operator fun invoke(vaultIds: List<Long>): VaultDeleteOutcome {
        val ids = vaultIds.filter { it < 0 }.distinct()
        return if (ids.isEmpty()) VaultDeleteOutcome(0) else repository.deleteItems(ids)
    }
}

class ObserveVaultOverview @Inject constructor(private val repository: VaultRepository) {
    operator fun invoke(): Flow<VaultOverview> = repository.observeOverview()
}

/** The request that deletes the originals of encrypted items; null when none needs deleting. */
class RequestVaultOriginalsDelete @Inject constructor(private val repository: VaultRepository) {
    suspend operator fun invoke(): ConsentRequest? = repository.requestOriginalsDelete()
}

/** Secures what needs no consent (original gone or another photo); returns how many items. */
class SecureVanishedVaultOriginals @Inject constructor(private val repository: VaultRepository) {
    suspend operator fun invoke(): Int = repository.secureVanishedOriginals()
}

/** Finishes a [RequestVaultOriginalsDelete] request; returns how many items became SECURED. */
class CompleteVaultOriginalsDelete @Inject constructor(private val repository: VaultRepository) {
    suspend operator fun invoke(request: ConsentRequest, granted: Boolean): Int =
        repository.completeOriginalsDelete(request, granted)
}
