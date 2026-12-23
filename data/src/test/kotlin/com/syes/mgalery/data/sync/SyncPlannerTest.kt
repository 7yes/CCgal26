package com.syes.mgalery.data.sync

import com.syes.mgalery.domain.model.MediaAccess
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncPlannerTest {

    private val cursor = VolumeCursor(version = "v1", generation = 42)

    @Test
    fun `first sync is full`() {
        assertEquals(
            ScanPlan.Full,
            SyncPlanner.plan(
                MediaAccess.FULL,
                previousAccess = null,
                cursor = null,
                currentVersion = "v1",
            ),
        )
    }

    @Test
    fun `same version with full access is incremental`() {
        assertEquals(
            ScanPlan.Incremental(42),
            SyncPlanner.plan(MediaAccess.FULL, MediaAccess.FULL, cursor, "v1"),
        )
    }

    @Test
    fun `a new MediaStore version is full`() {
        assertEquals(
            ScanPlan.Full,
            SyncPlanner.plan(MediaAccess.FULL, MediaAccess.FULL, cursor, "v2"),
        )
    }

    @Test
    fun `partial access is always full`() {
        assertEquals(
            ScanPlan.Full,
            SyncPlanner.plan(MediaAccess.PARTIAL, MediaAccess.PARTIAL, cursor, "v1"),
        )
    }

    @Test
    fun `regaining full access is full`() {
        assertEquals(
            ScanPlan.Full,
            SyncPlanner.plan(MediaAccess.FULL, MediaAccess.PARTIAL, cursor, "v1"),
        )
    }

    @Test
    fun `an index built before videos is full`() {
        assertEquals(
            ScanPlan.Full,
            SyncPlanner.plan(
                MediaAccess.FULL,
                MediaAccess.FULL,
                cursor,
                "v1",
                indexVersion = LEGACY_INDEX_VERSION,
            ),
        )
    }
}
