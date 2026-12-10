package com.syes.mgalery.data.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.syes.mgalery.domain.model.MediaAccess
import javax.inject.Inject
import kotlinx.coroutines.flow.first

interface SyncStateStore {
    suspend fun read(): SyncState
    suspend fun write(state: SyncState)
}

class DataStoreSyncStateStore @Inject constructor(private val dataStore: DataStore<Preferences>) :
    SyncStateStore {

    override suspend fun read(): SyncState {
        val prefs = dataStore.data.first()
        return SyncState(
            access = prefs[ACCESS]?.let { name ->
                MediaAccess.entries.firstOrNull { it.name == name }
            },
            cursors = prefs[CURSORS].orEmpty().mapNotNull(::decode).toMap(),
        )
    }

    override suspend fun write(state: SyncState) {
        dataStore.edit { prefs ->
            val access = state.access
            if (access == null) prefs.remove(ACCESS) else prefs[ACCESS] = access.name
            prefs[CURSORS] =
                state.cursors.map { (volume, cursor) -> encode(volume, cursor) }.toSet()
        }
    }

    private companion object {
        val ACCESS = stringPreferencesKey("sync_access")
        val CURSORS = stringSetPreferencesKey("sync_cursors")

        // "volume|version|generation". Volume names never contain '|'; versions are opaque, so split on the first and last.
        fun encode(volume: String, cursor: VolumeCursor) =
            "$volume|${cursor.version}|${cursor.generation}"

        fun decode(raw: String): Pair<String, VolumeCursor>? {
            val first = raw.indexOf('|')
            val last = raw.lastIndexOf('|')
            if (first <= 0 || last <= first) return null
            val generation = raw.substring(last + 1).toLongOrNull() ?: return null
            return raw.substring(0, first) to
                VolumeCursor(raw.substring(first + 1, last), generation)
        }
    }
}
