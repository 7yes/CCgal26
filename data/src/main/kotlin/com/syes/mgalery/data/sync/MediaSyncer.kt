package com.syes.mgalery.data.sync

import android.util.Log
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TrashDao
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
 * - Keeps `trash_log` honest: entries of restored pictures are pruned, and before every sync or refresh a
 *   volume's entries are dropped unless its stored cursor has the current MediaStore version (a new version
 *   may reuse IDs; a missing cursor can't vouch for them either).
 */
@Singleton
class MediaSyncer @Inject constructor(
    private val source: MediaStoreSource,
    private val dao: MediaDao,
    private val stateStore: SyncStateStore,
    private val accessRepository: MediaAccessRepository,
    private val trashDao: TrashDao,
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
            forgetLogsOfChangedVolumes(mounted, previous)
            dao.markOtherVolumesUnavailable(mounted.keys.toList())
            val cursors = buildMap {
                for ((volume, version) in mounted) {
                    val cursor = previous.cursors[volume]
                    val plan = SyncPlanner.plan(access, previous.access, cursor, version)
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
            trashDao.pruneRestored()
            stateStore.write(SyncState(access, cursors))
        }
    }

    /**
     * Re-reads [ids] right after Veil changed them (trash, restore, delete), so the index doesn't
     * wait for MediaStore's change notification; rows on an unmounted volume are hidden. Returns
     * false when MediaStore can't be read (no access). Throws if a MediaStore query fails.
     */
    suspend fun refresh(ids: Collection<Long>): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val access = accessRepository.access()
            if (access == MediaAccess.NONE) return@withLock false
            val mounted = source.volumes()
            // Auto-empty runs right after a refresh, possibly in a fresh process: check here too.
            forgetLogsOfChangedVolumes(mounted, stateStore.read())
            val byVolume = ids.toList().chunked(SQL_CHUNK)
                .flatMap { dao.volumesOf(it) }
                .groupBy(keySelector = { it.volumeName }, valueTransform = { it.id })
            for ((volume, volumeIds) in byVolume) {
                if (volume !in mounted) {
                    // Not readable right now: hide but keep, like sync() does.
                    volumeIds.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
                    continue
                }
                val found = HashSet<Long>()
                source.scanIds(volume, volumeIds) { rows ->
                    rows.forEach { found += it.id }
                    dao.upsert(rows.map { it.toEntity() })
                }
                val gone = volumeIds.filterNot { it in found }
                if (access == MediaAccess.FULL) {
                    gone.chunked(SQL_CHUNK).forEach { dao.delete(it) }
                } else {
                    gone.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
                }
            }
            trashDao.pruneRestored()
            true
        }
    }

    /**
     * A new MediaStore version may reuse IDs, so a logged ID could point at a picture Veil never
     * trashed. Only a stored cursor with the current version vouches for a volume's IDs.
     */
    private suspend fun forgetLogsOfChangedVolumes(
        mounted: Map<String, String>,
        previous: SyncState,
    ) {
        for ((volume, version) in mounted) {
            if (previous.cursors[volume]?.version != version) trashDao.forgetVolume(volume)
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
            // Gone from MediaStore: drop the rows (favorites and trash log cascade).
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
