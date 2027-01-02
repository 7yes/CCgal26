package com.syes.mgalery.data.privacy

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.syes.mgalery.domain.repository.RevealSelectionRepository
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Spec §5.3 `revealSelection`: a set of private tag IDs (as text) in the settings DataStore. */
class DataStoreRevealSelectionRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : RevealSelectionRepository {

    // An unreadable file reveals nothing.
    override val selection: Flow<Set<Long>> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs ->
            prefs[REVEAL_SELECTION].orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }
        }
        .distinctUntilChanged()

    override suspend fun setRevealed(tagId: Long, revealed: Boolean) {
        dataStore.edit { prefs ->
            val current = prefs[REVEAL_SELECTION].orEmpty()
            val id = tagId.toString()
            prefs[REVEAL_SELECTION] = if (revealed) current + id else current - id
        }
    }

    private companion object {
        val REVEAL_SELECTION = stringSetPreferencesKey("reveal_selection")
    }
}
