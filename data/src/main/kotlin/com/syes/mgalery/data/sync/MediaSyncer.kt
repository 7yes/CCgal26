package com.syes.mgalery.data.sync

import android.util.Log
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Mirrors MediaStore into Room, one volume at a time.
 *
 * - Never runs without photo access: a revoked grant must not wipe favorites (or, later, private tags).
 * - Reads the volume's generation before scanning, so changes made during the scan are re-read next time.
 * - Presence always comes from the compact ID query, never from the scan (a long cross-process cursor is not a
 *   snapshot and can skip rows); rows Room lacks are re-read by ID.
 * - Deletes only what MediaStore no longer has under full access; rows outside a partial selection or on an
 *   unmounted volume are marked unavailable instead.
 * - A volume that fails keeps its rows and gets no cursor (full scan next time); other volumes still sync.
 */
@Singleton
class MediaSyncer @Inject constructor(
    private val source: MediaStoreSource,
    private val dao: MediaDao,
    private val stateStore: SyncStateStore,
    private val accessRepository: MediaAccessRepository,
) {
    private val mutex = Mutex()

    suspend fun sync() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val access = accessRepository.access()
            if (access == MediaAccess.NONE) return@withLock
            val previous = stateStore.read()
            val mounted = source.volumes()
            // Nothing readable right now: leave the index as it is.
            if (mounted.isEmpty()) return@withLock
            dao.markOtherVolumesUnavailable(mounted.keys.toList())
            val cursors = buildMap {
                for ((volume, version) in mounted) {
                    val plan = SyncPlanner.plan(
                        access,
                        previous.access,
                        previous.cursors[volume],
                        version,
                    )
                    try {
                        put(volume, VolumeCursor(version, syncVolume(volume, plan, access)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // No cursor for this volume: it gets a full scan next time. Other volumes still sync.
                        Log.w(TAG, "Sync failed for volume $volume", e)
                    }
                }
            }
            stateStore.write(SyncState(access, cursors))
        }
    }

    /** Returns the generation to resume from for [volume]. */
    private suspend fun syncVolume(volume: String, plan: ScanPlan, access: MediaAccess): Long {
        // Snapshot first: anything that changes while we scan gets a higher generation and is re-read next time.
        val generation = source.generation(volume)
        source.scan(volume, (plan as? ScanPlan.Incremental)?.sinceGeneration) { rows ->
            dao.upsert(rows.map { it.toEntity() })
        }
        // A long scan is not a snapshot, so presence always comes from the compact ID query.
        val present = source.ids(volume)
        val indexed = dao.idsIn(volume).toHashSet()
        // In MediaStore but not in Room: skipped by the scan, or the index was reset while cursors survived.
        val notIndexed = present.filterNot { it in indexed }
        if (notIndexed.isNotEmpty()) {
            source.scanIds(volume, notIndexed) { rows -> dao.upsert(rows.map { it.toEntity() }) }
        }
        val missing = indexed.filterNot { it in present }
        if (access == MediaAccess.FULL) {
            // Gone from MediaStore: drop the rows (favorites cascade).
            missing.chunked(SQL_CHUNK).forEach { dao.delete(it) }
            dao.markVolumeAvailable(volume)
        } else {
            // Outside the user's selection: hide but keep, so favorites survive a later "Allow all".
            missing.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
        }
        return generation
    }

    private companion object {
        const val TAG = "MediaSyncer"

        /** Stays far below SQLite's bound-parameter limit. */
        const val SQL_CHUNK = 500
    }
}
