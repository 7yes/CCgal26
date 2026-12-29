package com.syes.mgalery.data.sync

import android.util.Log
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.db.VAULT_VOLUME
import com.syes.mgalery.data.db.checkpointUntilTruncated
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
 * - After an index schema change (`INDEX_VERSION`, e.g. videos) every volume gets one full scan
 *   without comparing fingerprints: rows, favorites, tags and the trash log stay as they are.
 * - Never drops on the ID query's word alone: it may be partial, so every missing ID is confirmed
 *   by a targeted `scanIds` first (rows still there are stored, only the absent ones dropped).
 * - A volume that fails keeps its rows; it also keeps its old cursor when that one is for the
 *   current MediaStore version, access is and was full and the index version is current (the
 *   next sync is incremental from it), otherwise it gets none (full scan next time). Other
 *   volumes still sync. A volume that is only unmounted keeps its cursor.
 * - Keeps app data on the right picture: an indexed ID that comes back on another volume, or with
 *   another fingerprint on a volume whose cursor doesn't vouch for the MediaStore version, may be
 *   another picture reusing the ID. Its old row is deleted first, so favorites, trash-log entries
 *   and regular tags cascade instead of moving; private tags stay on the ID. Vouched volumes never
 *   compare fingerprints: an edit made by another app keeps the picture's tags. A cursor with the
 *   current version that a partial grant left unverified still vouches for the rows its check
 *   could see: only rows hidden at the time (unavailable) are compared.
 * - Keeps private photos private, whatever MediaStore does (`MediaDao.store`), matching by
 *   fingerprint on any volume and in every sync, and only ever adding private tags:
 *   - every dropped row (gone, or its ID reused; by sync or refresh) pushes its **private** tags
 *     to the indexed rows with its fingerprint (a copy indexed earlier: a move split across
 *     passes) and carries them;
 *   - a new ID, or a row whose fingerprint changed (indexed before the file was complete),
 *     inherits the carried private tags and those of an unavailable row with its fingerprint
 *     (a photo moved outside a partial grant).
 *   Carried private tags are never forgotten by the sync: a rebuild may re-index a photo long
 *   after Veil synced. Deleting the tag removes them, and removing it from a photo by hand
 *   forgets those carried for that photo. Regular tags are carried and inherited only while
 *   verifying, and forgotten once the volume completes a verifying sync with full access, the
 *   only sync that writes a verified cursor.
 * - Never touches vault rows (negative ids, `VAULT_VOLUME`; not in MediaStore): no scan, cursor,
 *   drop, hide or tag exchange. The original of an ENCRYPTED vault item is dropped plainly, with
 *   nothing carried (the vault row holds its tags; see `MediaDao`).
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

    /** Rows were dropped and the log has not been truncated since. */
    @Volatile
    private var scrubPending = false

    suspend fun sync() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val access = accessRepository.access()
            if (access == MediaAccess.NONE) return@withLock
            val previous = stateStore.read()
            val mounted = mountedVolumes()
            // Nothing readable right now: leave the index as it is.
            if (mounted.isEmpty()) return@withLock
            forgetLogsOfChangedVolumes(mounted, previous)
            dao.markOtherVolumesUnavailable(mounted.keys.toList())
            val cursors = buildMap {
                for ((volume, version) in mounted) {
                    val cursor = previous.cursors[volume]
                    val plan = SyncPlanner.plan(
                        access,
                        previous.access,
                        cursor,
                        version,
                        previous.indexVersion,
                    )
                    val verify = !previous.vouchesFor(volume, version)
                    val trustAvailable = previous.trustsAvailableRows(volume, version)
                    try {
                        val generation =
                            syncVolume(volume, plan, access, verify, trustAvailable)
                        // Under partial access a verifying sync can't see rows outside the
                        // selection: the next sync verifies them.
                        val verified = !verify || access == MediaAccess.FULL
                        put(volume, VolumeCursor(version, generation, verified))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Other volumes still sync. This one keeps its rows and, unless its old
                        // cursor is safe to resume from, gets no cursor (a full scan next time).
                        Log.w(TAG, "Sync failed for volume $volume", e)
                        if (cursor != null &&
                            cursor.version == version &&
                            access == MediaAccess.FULL &&
                            previous.access == MediaAccess.FULL &&
                            previous.indexVersion == INDEX_VERSION
                        ) {
                            // Generations only grow and stored rows are idempotent upserts: the
                            // next sync is incremental from the old generation, and the volume's
                            // trash log (kept while the cursor's version matches) survives.
                            put(volume, cursor)
                        }
                    }
                }
            }
            trashDao.pruneStale()
            // A volume that is only unmounted keeps its cursor: back with the same version, its IDs
            // are still vouched for (no fingerprint check, trash log kept). Not after an index
            // schema change: the state is stamped with the current version, so a cursor made under
            // the old one would plan Incremental and skip what that version never indexed.
            val unmounted = if (previous.indexVersion == INDEX_VERSION) {
                previous.cursors.filterKeys { it !in mounted && it != VAULT_VOLUME }
            } else {
                emptyMap()
            }
            stateStore.write(SyncState(access, unmounted + cursors))
        }
        scrubIfPending()
    }

    /**
     * Re-reads [ids] right after Veil changed them (trash, restore, delete), so the index doesn't
     * wait for MediaStore's change notification; rows on an unmounted volume are hidden. Returns
     * false when MediaStore can't be read (no access). Throws if a MediaStore query fails.
     */
    suspend fun refresh(ids: Collection<Long>): Boolean = withContext(Dispatchers.IO) {
        val refreshed = mutex.withLock {
            val access = accessRepository.access()
            if (access == MediaAccess.NONE) return@withLock false
            val mounted = mountedVolumes()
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
                val trustAvailable = previous.trustsAvailableRows(volume, version)
                val found = HashSet<Long>()
                source.scanIds(volume, volumeIds) { rows ->
                    rows.forEach { found += it.id }
                    dao.store(rows.map { it.toEntity() }, verify, trustAvailable)
                }
                // Confirmed by ID just above: only what scanIds didn't return is gone.
                val gone = volumeIds.filterNot { it in found }
                if (access == MediaAccess.FULL) {
                    // A gone row may be a picture whose ID changed: keep its private tags, and
                    // while verifying its regular ones too.
                    gone.chunked(SQL_CHUNK).forEach { drop(it, verify) }
                } else {
                    gone.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
                }
            }
            trashDao.pruneStale()
            true
        }
        scrubIfPending()
        refreshed
    }

    /**
     * Indexes MediaStore ids Room doesn't have yet (a file Veil just wrote, e.g. a restored one),
     * without waiting for MediaStore's change notification. Ids already indexed, non-positive ids
     * and the vault pseudo-volume are never touched. Returns false when nothing can be read (no
     * access, [volume] not mounted); throws if a MediaStore query fails (nothing is stored then).
     */
    suspend fun index(volume: String, ids: Collection<Long>): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (volume == VAULT_VOLUME) return@withLock false
                if (accessRepository.access() == MediaAccess.NONE) return@withLock false
                val version = mountedVolumes()[volume] ?: return@withLock false
                val candidates = ids.filter { it > 0 }.distinct()
                val known = candidates.chunked(SQL_CHUNK)
                    .flatMap { dao.identities(it) }
                    .map { it.id }
                    .toHashSet()
                val fresh = candidates.filterNot { it in known }
                if (fresh.isEmpty()) return@withLock true
                val previous = stateStore.read()
                val verify = !previous.vouchesFor(volume, version)
                val trustAvailable = previous.trustsAvailableRows(volume, version)
                source.scanIds(volume, fresh) { rows ->
                    dao.store(rows.map { it.toEntity() }, verify, trustAvailable)
                }
                true
            }
        }

    /**
     * MediaStore's mounted volumes. The vault pseudo-volume is never one of them (its rows aren't
     * in MediaStore): it gets no scan, no cursor and no MediaStore query, whatever the source says.
     */
    private fun mountedVolumes(): Map<String, String> =
        source.volumes().filterKeys { it != VAULT_VOLUME }

    /**
     * A new MediaStore version may reuse IDs, so a logged ID could point at a picture Veil never
     * trashed. Only a stored cursor with the current version keeps the log (Veil only trashes rows
     * it can see, and `refresh` re-reads them).
     */
    private suspend fun forgetLogsOfChangedVolumes(
        mounted: Map<String, String>,
        previous: SyncState,
    ) {
        for ((volume, version) in mounted) {
            if (!previous.versionMatches(volume, version)) trashDao.forgetVolume(volume)
        }
    }

    /** Returns the generation to resume from for [volume]. */
    private suspend fun syncVolume(
        volume: String,
        plan: ScanPlan,
        access: MediaAccess,
        verify: Boolean,
        trustAvailable: Boolean,
    ): Long {
        // Snapshot first: anything that changes while we scan gets a higher generation and is re-read next time.
        val generation = source.generation(volume)
        val scanned = HashSet<Long>()
        source.scan(volume, (plan as? ScanPlan.Incremental)?.sinceGeneration) { rows ->
            rows.forEach { scanned += it.id }
            dao.store(rows.map { it.toEntity() }, verify, trustAvailable)
        }
        // A long scan is not a snapshot, so presence always comes from the compact ID query.
        val present = source.ids(volume)
        val indexed = dao.idsIn(volume).toHashSet()
        val unread = if (verify) {
            // Every present row must pass the fingerprint check before the new cursor vouches for
            // the volume: an indexed ID the scan skipped may be another picture now. With
            // [trustAvailable] the rows the last check saw (available) already passed it.
            val unchecked = if (trustAvailable) dao.unavailableIdsIn(volume).toHashSet() else null
            present.filter {
                it !in scanned && (unchecked == null || it !in indexed || it in unchecked)
            }
        } else {
            // In MediaStore but not in Room: skipped by the scan, or the index was reset while
            // cursors survived.
            present.filterNot { it in indexed }
        }
        if (unread.isNotEmpty()) {
            source.scanIds(volume, unread) { rows ->
                dao.store(rows.map { it.toEntity() }, verify, trustAvailable)
            }
        }
        val missing =
            confirmMissing(volume, indexed.filterNot { it in present }, verify, trustAvailable)
        if (access == MediaAccess.FULL) {
            // Gone from MediaStore: drop the rows (favorites and trash log cascade). Private tags
            // are carried: the picture may come back under a new ID (late re-index, move).
            missing.chunked(SQL_CHUNK).forEach { drop(it, verify) }
            dao.markVolumeAvailable(volume)
            // Every present row was checked: carried regular tags nobody matched belong to gone
            // pictures. Carried private tags stay (see the class doc).
            if (verify) dao.forgetCarriedRegularTags(volume)
        } else {
            // Outside the user's selection: hide but keep, so favorites survive a later "Allow all".
            missing.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
        }
        return generation
    }

    /**
     * The ID query may be partial (a long cursor is not a snapshot), so before anything is dropped
     * or hidden every candidate is asked for by ID: rows MediaStore still returns are stored as
     * usual and are not missing. No query at all when nothing is missing.
     */
    private suspend fun confirmMissing(
        volume: String,
        candidates: List<Long>,
        verify: Boolean,
        trustAvailable: Boolean,
    ): List<Long> {
        if (candidates.isEmpty()) return candidates
        val found = HashSet<Long>()
        source.scanIds(volume, candidates) { rows ->
            rows.forEach { found += it.id }
            dao.store(rows.map { it.toEntity() }, verify, trustAvailable)
        }
        return candidates.filterNot { it in found }
    }

    /**
     * Deletes [ids], keeping their private tags (pushed to indexed twins and carried), and while
     * verifying carrying their regular ones too. The original of an ENCRYPTED vault item keeps
     * nothing (the carry queries skip it, see `MediaDao`): the vault row holds its tags, and a
     * carried tag would re-encrypt the file after a move-out.
     */
    private suspend fun drop(ids: List<Long>, verify: Boolean) {
        if (verify) dao.dropKeepingTags(ids) else dao.dropKeepingPrivateTags(ids)
        scrubPending = true
    }

    /**
     * A dropped row (the real name and folder of an original deleted elsewhere) leaves its page
     * images in the write-ahead log and the old page in the main file until a truncating
     * checkpoint. Runs after the mutex is released; a busy log (a reader) keeps the flag, so the
     * next sync or refresh tries again, as does the vault sweeper.
     */
    private suspend fun scrubIfPending() {
        if (!scrubPending) return
        scrubPending = !checkpointUntilTruncated(dao::walCheckpoint)
    }

    /** A cursor for the current version, verified: fingerprints needn't be compared. */
    private fun SyncState.vouchesFor(volume: String, version: String): Boolean =
        cursors[volume]?.let { it.version == version && it.verified } == true

    private fun SyncState.versionMatches(volume: String, version: String): Boolean =
        cursors[volume]?.version == version

    /**
     * A cursor for the current version that a partial grant left unverified: its check saw every
     * row then available, so only unavailable ones need comparing. M3 cursors checked nothing.
     */
    private fun SyncState.trustsAvailableRows(volume: String, version: String): Boolean =
        !fromLegacy && versionMatches(volume, version)

    private companion object {
        const val TAG = "MediaSyncer"

        /** Stays far below SQLite's bound-parameter limit. */
        const val SQL_CHUNK = 500
    }
}
