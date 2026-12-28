package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.VaultDao
import com.syes.mgalery.data.db.VaultJobSeed
import com.syes.mgalery.domain.model.VaultOverview
import com.syes.mgalery.domain.repository.VaultRepository
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class RoomVaultRepository @Inject constructor(
    private val dao: VaultDao,
    private val storage: VaultStorage,
) : VaultRepository {

    // Name allocation checks the disk (`VaultStorage.newName`): off the caller's thread.
    override suspend fun enqueueMoveIn(mediaIds: List<Long>): Int = withContext(Dispatchers.IO) {
        val originals = mediaIds.distinct()
        if (originals.isEmpty()) return@withContext 0
        // Two names per original, distinct from each other and from every other name of this batch
        // (`newName` only checks files on disk, which do not exist yet).
        val used = HashSet<String>()
        fun fresh(): String {
            while (true) {
                val name = storage.newName()
                if (used.add(name)) return name
            }
        }
        val seeds = originals.map { VaultJobSeed(it, fileName = fresh(), thumbName = fresh()) }
        dao.enqueueMoveIn(seeds).size
    }

    /** One query, one row: the six counts can never be observed half updated. */
    override fun observeOverview(): Flow<VaultOverview> = dao.overviewCounts().map {
        VaultOverview(
            queued = it.queued,
            running = it.running,
            failed = it.failed,
            awaitingOriginalDelete = it.encrypted,
            restoring = it.restoring,
            secured = it.secured,
        )
    }.distinctUntilChanged()
}
