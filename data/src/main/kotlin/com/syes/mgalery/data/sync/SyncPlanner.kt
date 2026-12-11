package com.syes.mgalery.data.sync

import com.syes.mgalery.domain.model.MediaAccess

/**
 * Per-volume progress: the MediaStore version and the highest generation already mirrored.
 * [verified]: every row of the volume was checked against its fingerprint for this version. A
 * verifying sync under partial access can't see rows outside the selection, so it isn't.
 */
data class VolumeCursor(val version: String, val generation: Long, val verified: Boolean = true)

/**
 * [fromLegacy]: the cursors were migrated from M3, which never compared fingerprints, so not even
 * the rows a partial grant showed were checked. Never stored: the next write drops the M3 key.
 */
data class SyncState(
    val access: MediaAccess?,
    val cursors: Map<String, VolumeCursor>,
    val fromLegacy: Boolean = false,
)

sealed interface ScanPlan {
    /** Read every row of the volume. */
    data object Full : ScanPlan

    /** Read rows changed after [sinceGeneration], then compare IDs to find deletions. */
    data class Incremental(val sinceGeneration: Long) : ScanPlan
}

internal object SyncPlanner {
    fun plan(
        access: MediaAccess,
        previousAccess: MediaAccess?,
        cursor: VolumeCursor?,
        currentVersion: String,
    ): ScanPlan = when {
        // A partial grant can add old photos (old generations): no shortcut is safe.
        access != MediaAccess.FULL -> ScanPlan.Full

        // Rows changed while access was partial were never seen.
        previousAccess != MediaAccess.FULL -> ScanPlan.Full

        // Generations are meaningless across MediaStore versions (e.g. after a data wipe).
        cursor == null || cursor.version != currentVersion -> ScanPlan.Full

        else -> ScanPlan.Incremental(cursor.generation)
    }
}
