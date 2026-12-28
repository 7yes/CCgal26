package com.syes.mgalery.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.syes.mgalery.data.access.AndroidMediaAccessRepository
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TagDao
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.db.VaultDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.media.RoomMediaRepository
import com.syes.mgalery.data.privacy.DataStoreRevealSelectionRepository
import com.syes.mgalery.data.privacy.InMemoryLockRepository
import com.syes.mgalery.data.settings.DataStoreSettingsRepository
import com.syes.mgalery.data.sync.AndroidMediaStoreSource
import com.syes.mgalery.data.sync.DataStoreSyncStateStore
import com.syes.mgalery.data.sync.MediaStoreSource
import com.syes.mgalery.data.sync.SyncStateStore
import com.syes.mgalery.data.tag.RoomTagRepository
import com.syes.mgalery.data.trash.ConsentRequestFactory
import com.syes.mgalery.data.trash.DataStoreAutoEmptyRepository
import com.syes.mgalery.data.trash.MediaStoreConsentRequestFactory
import com.syes.mgalery.data.trash.PendingIntentSilentSender
import com.syes.mgalery.data.trash.RoomTrashRepository
import com.syes.mgalery.data.trash.SilentConsentSender
import com.syes.mgalery.data.trash.WorkManagerAutoEmptyScheduler
import com.syes.mgalery.data.vault.AndroidKeystoreVaultKeyProvider
import com.syes.mgalery.data.vault.RoomVaultRepository
import com.syes.mgalery.data.vault.VaultKeyProvider
import com.syes.mgalery.domain.repository.AutoEmptyRepository
import com.syes.mgalery.domain.repository.AutoEmptyScheduler
import com.syes.mgalery.domain.repository.LockRepository
import com.syes.mgalery.domain.repository.MediaAccessRepository
import com.syes.mgalery.domain.repository.MediaRepository
import com.syes.mgalery.domain.repository.RevealSelectionRepository
import com.syes.mgalery.domain.repository.SettingsRepository
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.repository.TrashRepository
import com.syes.mgalery.domain.repository.VaultRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    @Provides
    @Singleton
    fun providePreferencesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { context.preferencesDataStoreFile("veil_settings") },
        )

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): VeilDatabase =
        Room.databaseBuilder(context, VeilDatabase::class.java, "veil.db")
            .addCallback(VeilDatabase.SeedCallback)
            .build()

    @Provides
    fun provideMediaDao(database: VeilDatabase): MediaDao = database.mediaDao()

    @Provides
    fun provideTrashDao(database: VeilDatabase): TrashDao = database.trashDao()

    @Provides
    fun provideTagDao(database: VeilDatabase): TagDao = database.tagDao()

    @Provides
    fun provideVaultDao(database: VeilDatabase): VaultDao = database.vaultDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {
    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: DataStoreSettingsRepository): SettingsRepository

    @Binds
    @Singleton
    abstract fun bindMediaRepository(impl: RoomMediaRepository): MediaRepository

    @Binds
    abstract fun bindMediaAccessRepository(
        impl: AndroidMediaAccessRepository,
    ): MediaAccessRepository

    @Binds
    abstract fun bindMediaStoreSource(impl: AndroidMediaStoreSource): MediaStoreSource

    @Binds
    abstract fun bindSyncStateStore(impl: DataStoreSyncStateStore): SyncStateStore

    @Binds
    @Singleton
    abstract fun bindTrashRepository(impl: RoomTrashRepository): TrashRepository

    @Binds
    @Singleton
    abstract fun bindTagRepository(impl: RoomTagRepository): TagRepository

    @Binds
    @Singleton
    abstract fun bindLockRepository(impl: InMemoryLockRepository): LockRepository

    @Binds
    abstract fun bindRevealSelectionRepository(
        impl: DataStoreRevealSelectionRepository,
    ): RevealSelectionRepository

    @Binds
    abstract fun bindConsentRequestFactory(
        impl: MediaStoreConsentRequestFactory,
    ): ConsentRequestFactory

    @Binds
    abstract fun bindAutoEmptyRepository(impl: DataStoreAutoEmptyRepository): AutoEmptyRepository

    @Binds
    abstract fun bindAutoEmptyScheduler(impl: WorkManagerAutoEmptyScheduler): AutoEmptyScheduler

    @Binds
    abstract fun bindSilentConsentSender(impl: PendingIntentSilentSender): SilentConsentSender

    @Binds
    @Singleton
    abstract fun bindVaultRepository(impl: RoomVaultRepository): VaultRepository

    @Binds
    @Singleton
    abstract fun bindVaultKeyProvider(impl: AndroidKeystoreVaultKeyProvider): VaultKeyProvider
}
