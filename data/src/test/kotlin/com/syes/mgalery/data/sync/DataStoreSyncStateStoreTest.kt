package com.syes.mgalery.data.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.syes.mgalery.domain.model.MediaAccess
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreSyncStateStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `empty by default`() = runTest {
        assertEquals(
            SyncState(access = null, cursors = emptyMap()),
            DataStoreSyncStateStore(dataStore()).read(),
        )
    }

    @Test
    fun `round-trips access and cursors, even when a version contains the separator`() = runTest {
        val store = DataStoreSyncStateStore(dataStore())
        val state = SyncState(
            access = MediaAccess.PARTIAL,
            cursors = mapOf(
                "external_primary" to VolumeCursor(version = "a|b", generation = 12),
                "1234-5678" to VolumeCursor(version = "x", generation = 3, verified = false),
            ),
        )
        store.write(state)
        assertEquals(state, store.read())
    }

    @Test
    fun `cursors from before M4 are never verified, whatever the access`() = runTest {
        val dataStore = dataStore()
        val store = DataStoreSyncStateStore(dataStore)
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("sync_access")] = "PARTIAL"
            prefs[LEGACY] = setOf("external_primary|v1|12")
        }
        assertEquals(
            VolumeCursor("v1", 12, verified = false),
            store.read().cursors["external_primary"],
        )

        dataStore.edit { it[stringPreferencesKey("sync_access")] = "FULL" }
        assertEquals(
            VolumeCursor("v1", 12, verified = false),
            store.read().cursors["external_primary"],
        )

        assertEquals(true, store.read().fromLegacy)

        store.write(store.read().copy(fromLegacy = false))
        assertNull(dataStore.data.first()[LEGACY])
        assertEquals(
            VolumeCursor("v1", 12, verified = false),
            store.read().cursors["external_primary"],
        )
        assertEquals(false, store.read().fromLegacy)
    }

    @Test
    fun `an index stored before videos reads as the legacy index version`() = runTest {
        val dataStore = dataStore()
        val store = DataStoreSyncStateStore(dataStore)
        dataStore.edit {
            it[stringSetPreferencesKey("sync_cursors_v2")] =
                setOf("external_primary|v1|12|1")
        }
        assertEquals(LEGACY_INDEX_VERSION, store.read().indexVersion)

        store.write(store.read().copy(indexVersion = INDEX_VERSION))
        assertEquals(INDEX_VERSION, store.read().indexVersion)
    }

    private fun TestScope.dataStore(): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = backgroundScope,
        produceFile = { File(tmp.root, "sync.preferences_pb") },
    )

    private companion object {
        val LEGACY = stringSetPreferencesKey("sync_cursors")
    }
}
