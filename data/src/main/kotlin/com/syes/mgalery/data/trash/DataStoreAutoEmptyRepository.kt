package com.syes.mgalery.data.trash

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import com.syes.mgalery.domain.repository.AutoEmptyRepository
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

class DataStoreAutoEmptyRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : AutoEmptyRepository {

    override suspend fun leftAt(): Long? = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .first()[LEFT_AT]

    override suspend fun setLeftAt(epochMillis: Long) {
        dataStore.edit { it[LEFT_AT] = epochMillis }
    }

    override suspend fun clearLeftAt() {
        dataStore.edit { it.remove(LEFT_AT) }
    }

    private companion object {
        val LEFT_AT = longPreferencesKey("auto_empty_left_at")
    }
}
