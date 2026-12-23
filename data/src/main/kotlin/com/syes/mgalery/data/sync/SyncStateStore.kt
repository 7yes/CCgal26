package com.syes.mgalery.data.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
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
        val access = prefs[ACCESS]?.let { name ->
            MediaAccess.entries.firstOrNull { it.name == name }
        }
        val stored = prefs[CURSORS]
        // Cursors without a stored schema were written before videos were indexed.
        val hasCursors = stored != null || prefs[LEGACY_CURSORS] != null
        val indexVersion =
            prefs[INDEX_VERSION_KEY] ?: if (hasCursors) LEGACY_INDEX_VERSION else INDEX_VERSION
        if (stored != null) {
            return SyncState(
                access,
                stored.mapNotNull(::decode).toMap(),
                indexVersion = indexVersion,
            )
        }
        // M3 cursors have no flag and M3 never compared fingerprints: one extra verifying sync of
        // every row is the safe way in.
        val legacy =
            prefs[LEGACY_CURSORS]
                ?: return SyncState(access, emptyMap(), indexVersion = indexVersion)
        val cursors = legacy.mapNotNull(::decodeLegacy).toMap()
            .mapValues { (_, cursor) -> cursor.copy(verified = false) }
        return SyncState(access, cursors, fromLegacy = true, indexVersion = indexVersion)
    }

    override suspend fun write(state: SyncState) {
        dataStore.edit { prefs ->
            val access = state.access
            if (access == null) prefs.remove(ACCESS) else prefs[ACCESS] = access.name
            prefs[CURSORS] =
                state.cursors.map { (volume, cursor) -> encode(volume, cursor) }.toSet()
            prefs[INDEX_VERSION_KEY] = state.indexVersion
            prefs.remove(LEGACY_CURSORS)
        }
    }

    private companion object {
        val ACCESS = stringPreferencesKey("sync_access")
        val CURSORS = stringSetPreferencesKey("sync_cursors_v2")
        val INDEX_VERSION_KEY = intPreferencesKey("sync_index_version")
        val LEGACY_CURSORS = stringSetPreferencesKey("sync_cursors")

        // "volume|version|generation|1" (verified) or "…|0".
        fun encode(volume: String, cursor: VolumeCursor) =
            "$volume|${cursor.version}|${cursor.generation}|${if (cursor.verified) 1 else 0}"

        fun decode(raw: String): Pair<String, VolumeCursor>? {
            val flagAt = raw.lastIndexOf('|')
            if (flagAt <= 0) return null
            val verified = when (raw.substring(flagAt + 1)) {
                "1" -> true
                "0" -> false
                else -> return null
            }
            return decodeLegacy(raw.substring(0, flagAt))
                ?.let { (volume, cursor) -> volume to cursor.copy(verified = verified) }
        }

        // "volume|version|generation". Volume names never contain '|'; versions are opaque, so
        // split on the first and last.
        fun decodeLegacy(raw: String): Pair<String, VolumeCursor>? {
            val first = raw.indexOf('|')
            val last = raw.lastIndexOf('|')
            if (first <= 0 || last <= first) return null
            val generation = raw.substring(last + 1).toLongOrNull() ?: return null
            return raw.substring(0, first) to
                VolumeCursor(raw.substring(first + 1, last), generation)
        }
    }
}
