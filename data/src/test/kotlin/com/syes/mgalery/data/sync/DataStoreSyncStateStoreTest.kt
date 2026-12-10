package com.syes.mgalery.data.sync

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.syes.mgalery.domain.model.MediaAccess
import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreSyncStateStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `empty by default`() = runTest {
        assertEquals(SyncState(access = null, cursors = emptyMap()), store().read())
    }

    @Test
    fun `round-trips access and cursors, even when a version contains the separator`() = runTest {
        val store = store()
        val state = SyncState(
            access = MediaAccess.PARTIAL,
            cursors = mapOf(
                "external_primary" to VolumeCursor(version = "a|b", generation = 12),
                "1234-5678" to VolumeCursor(version = "x", generation = 3),
            ),
        )
        store.write(state)
        assertEquals(state, store.read())
    }

    private fun TestScope.store() = DataStoreSyncStateStore(
        PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "sync.preferences_pb") },
        ),
    )
}
