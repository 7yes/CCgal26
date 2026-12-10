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
 * - Never runs without photo access: a revoked grant must not wipe favorites or tags.
 * - Reads the volume's generation before scanning, so changes made during the scan are re-read
 *   next time.
 * - Presence always comes from the compact ID query, never from the scan (a long cross-process
 *   cursor is not a snapshot and can skip rows); rows Room lacks are re-read by ID, and so is
 *   every row the scan didn't deliver when fingerprints are being compared.
 * - Deletes only what MediaStore no longer has under full access; rows outside a partial
 *   selection or on an unmounted volume are marked unavailable instead.
 * - A volume that fails keeps its rows and gets no cursor (full scan next time); other volumes
 *   still sync. A volume that is only unmounted keeps its cursor.
 * - Keeps app data on the right picture: an indexed ID that comes back on another volume, or with
 *   another fingerprint on a volume whose cursor doesn't vouch for the MediaStore version, is
 *   another picture reusing the ID. Its old row is deleted first, so favorites, trash-log entries
 *   and tags cascade instead of moving. Vouched volumes never compare fingerprints: an edit made
 *   by another app keeps the picture's tags.
 * - Keeps `trash_log` honest: entries of pictures that left the bin or were trashed again
 *   elsewhere (another DATE_EXPIRES) are pruned, and before every sync or refresh a volume's
 *   entries are dropped unless its stored cursor has the current MediaStore version.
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
                    val verify = !previous.vouchesFor(volume, version)
                    try {
                        val generation = syncVolume(volume, plan, access, verify)
                        put(volume, VolumeCursor(version, generation))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // No cursor for this volume: it gets a full scan next time. Other volumes still sync.
                        Log.w(TAG, "Sync failed for volume $volume", e)
                    }
                }
            }
            trashDao.pruneStale()
            // A volume that is only unmounted keeps its cursor: back with the same version, its IDs
            // are still vouched for (no fingerprint check, trash log kept).
            val unmounted = previous.cursors.filterKeys { it !in mounted }
            stateStore.write(SyncState(access, unmounted + cursors))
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
            val previous = stateStore.read()
            // Auto-empty runs right after a refresh, possibly in a fresh process: check here too.
            forgetLogsOfChangedVolumes(mounted, previous)
            val byVolume = ids.toList().chunked(SQL_CHUNK)
                .flatMap { dao.volumesOf(it) }
                .groupBy(keySelector = { it.volumeName }, valueTransform = { it.id })
            for ((volume, volumeIds) in byVolume) {
                val version = mounted[volume]
                if (version == null) {
                    // Not readable right now: hide but keep, like sync() does.
                    volumeIds.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
                    continue
                }
                val verify = !previous.vouchesFor(volume, version)
                val found = HashSet<Long>()
                source.scanIds(volume, volumeIds) { rows ->
                    rows.forEach { found += it.id }
                    dao.store(rows.map { it.toEntity() }, verify)
                }
                val gone = volumeIds.filterNot { it in found }
                if (access == MediaAccess.FULL) {
                    gone.chunked(SQL_CHUNK).forEach { dao.delete(it) }
                } else {
                    gone.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
                }
            }
            trashDao.pruneStale()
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
            if (!previous.vouchesFor(volume, version)) trashDao.forgetVolume(volume)
        }
    }

    /** Returns the generation to resume from for [volume]. */
    private suspend fun syncVolume(
        volume: String,
        plan: ScanPlan,
        access: MediaAccess,
        verify: Boolean,
    ): Long {
        // Snapshot first: anything that changes while we scan gets a higher generation and is re-read next time.
        val generation = source.generation(volume)
        val scanned = HashSet<Long>()
        source.scan(volume, (plan as? ScanPlan.Incremental)?.sinceGeneration) { rows ->
            rows.forEach { scanned += it.id }
            dao.store(rows.map { it.toEntity() }, verify)
        }
        // A long scan is not a snapshot, so presence always comes from the compact ID query.
        val present = source.ids(volume)
        val indexed = dao.idsIn(volume).toHashSet()
        val unread = if (verify) {
            // Every present row must pass the fingerprint check before the new cursor vouches for
            // the volume: an indexed ID the scan skipped may be another picture now.
            present.filterNot { it in scanned }
        } else {
            // In MediaStore but not in Room: skipped by the scan, or the index was reset while
            // cursors survived.
            present.filterNot { it in indexed }
        }
        if (unread.isNotEmpty()) {
            source.scanIds(volume, unread) { rows ->
                dao.store(rows.map { it.toEntity() }, verify)
            }
        }
        val missing = indexed.filterNot { it in present }
        if (access == MediaAccess.FULL) {
            // Gone from MediaStore: drop the rows (favorites, trash log and tags cascade).
            missing.chunked(SQL_CHUNK).forEach { dao.delete(it) }
            dao.markVolumeAvailable(volume)
        } else {
            // Outside the user's selection: hide but keep, so favorites survive a later "Allow all".
            missing.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
        }
        return generation
    }

    /** Only a stored cursor with the current MediaStore version vouches for a volume's IDs. */
    private fun SyncState.vouchesFor(volume: String, version: String): Boolean =
        cursors[volume]?.version == version

    private companion object {
        const val TAG = "MediaSyncer"

        /** Stays far below SQLite's bound-parameter limit. */
        const val SQL_CHUNK = 500
    }
}
