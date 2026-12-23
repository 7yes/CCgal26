package com.syes.mgalery.data.sync

import com.syes.mgalery.domain.model.MediaAccess

/**
 * Per-volume progress: the MediaStore version and the highest generation already mirrored.
 * [verified]: every row of the volume was checked against its fingerprint for this version. A
 * verifying sync under partial access can't see rows outside the selection, so it isn't.
 */
data class VolumeCursor(val version: String, val generation: Long, val verified: Boolean = true)

/** Index schema of the stored cursors: 1 mirrored only images, 2 images and videos. */
internal const val LEGACY_INDEX_VERSION = 1
internal const val INDEX_VERSION = 2

/**
 * [indexVersion]: what the mirrored rows cover. An older one forces one full rescan, so rows the
 * old index never read (videos) are picked up even though their generation is below the cursor.
 * [fromLegacy]: the cursors were migrated from M3, which never compared fingerprints, so not even
 * the rows a partial grant showed were checked. Never stored: the next write drops the M3 key.
 */
data class SyncState(
    val access: MediaAccess?,
    val cursors: Map<String, VolumeCursor>,
    val fromLegacy: Boolean = false,
    val indexVersion: Int = INDEX_VERSION,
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
        indexVersion: Int = INDEX_VERSION,
    ): ScanPlan = when {
        // A partial grant can add old photos (old generations): no shortcut is safe.
        access != MediaAccess.FULL -> ScanPlan.Full

        // Rows changed while access was partial were never seen.
        previousAccess != MediaAccess.FULL -> ScanPlan.Full

        // Generations are meaningless across MediaStore versions (e.g. after a data wipe).
        cursor == null || cursor.version != currentVersion -> ScanPlan.Full

        // The index predates a media type: its cursor can't see rows that were always there.
        indexVersion != INDEX_VERSION -> ScanPlan.Full

        else -> ScanPlan.Incremental(cursor.generation)
    }
}
