package com.syes.mgalery.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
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
import com.syes.mgalery.data.vault.AndroidExternalSpace
import com.syes.mgalery.data.vault.AndroidKeystoreVaultKeyProvider
import com.syes.mgalery.data.vault.AndroidMediaStoreWriter
import com.syes.mgalery.data.vault.AndroidOriginalDetails
import com.syes.mgalery.data.vault.AndroidOriginalReader
import com.syes.mgalery.data.vault.AndroidThumbnailMaker
import com.syes.mgalery.data.vault.ExternalSpace
import com.syes.mgalery.data.vault.MediaStoreWriter
import com.syes.mgalery.data.vault.MoveOutProbe
import com.syes.mgalery.data.vault.MoveProbe
import com.syes.mgalery.data.vault.NoOpMoveOutProbe
import com.syes.mgalery.data.vault.NoOpMoveProbe
import com.syes.mgalery.data.vault.OriginalDetails
import com.syes.mgalery.data.vault.OriginalReader
import com.syes.mgalery.data.vault.ProxyFileOpener
import com.syes.mgalery.data.vault.RoomVaultContentReader
import com.syes.mgalery.data.vault.RoomVaultRepository
import com.syes.mgalery.data.vault.RoomVaultShareGrants
import com.syes.mgalery.data.vault.RoomVaultSweeper
import com.syes.mgalery.data.vault.StorageManagerProxyOpener
import com.syes.mgalery.data.vault.ThumbnailMaker
import com.syes.mgalery.data.vault.TokenGatedVaultShareSource
import com.syes.mgalery.data.vault.VaultContentReader
import com.syes.mgalery.data.vault.VaultKeyProvider
import com.syes.mgalery.data.vault.VaultMoveScheduler
import com.syes.mgalery.data.vault.VaultReconciler
import com.syes.mgalery.data.vault.VaultShareGrants
import com.syes.mgalery.data.vault.VaultShareSource
import com.syes.mgalery.data.vault.VaultSweeper
import com.syes.mgalery.data.vault.WorkManagerVaultMoveScheduler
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
        VeilDatabase.builder(context, "veil.db").build()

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

    // The repository holds no state, so the worker's reconcile may be a second instance of it.
    @Binds
    abstract fun bindVaultReconciler(impl: RoomVaultRepository): VaultReconciler

    @Binds
    @Singleton
    abstract fun bindVaultKeyProvider(impl: AndroidKeystoreVaultKeyProvider): VaultKeyProvider

    @Binds
    @Singleton
    abstract fun bindVaultMoveScheduler(impl: WorkManagerVaultMoveScheduler): VaultMoveScheduler

    @Binds
    @Singleton
    abstract fun bindVaultContentReader(impl: RoomVaultContentReader): VaultContentReader

    @Binds
    abstract fun bindVaultShareGrants(impl: RoomVaultShareGrants): VaultShareGrants

    @Binds
    abstract fun bindVaultShareSource(impl: TokenGatedVaultShareSource): VaultShareSource

    @Binds
    abstract fun bindProxyFileOpener(impl: StorageManagerProxyOpener): ProxyFileOpener

    @Binds
    abstract fun bindVaultSweeper(impl: RoomVaultSweeper): VaultSweeper

    @Binds
    abstract fun bindOriginalReader(impl: AndroidOriginalReader): OriginalReader

    @Binds
    abstract fun bindThumbnailMaker(impl: AndroidThumbnailMaker): ThumbnailMaker

    @Binds
    abstract fun bindOriginalDetails(impl: AndroidOriginalDetails): OriginalDetails

    @Binds
    abstract fun bindMoveProbe(impl: NoOpMoveProbe): MoveProbe

    @Binds
    abstract fun bindMoveOutProbe(impl: NoOpMoveOutProbe): MoveOutProbe

    @Binds
    abstract fun bindMediaStoreWriter(impl: AndroidMediaStoreWriter): MediaStoreWriter

    @Binds
    abstract fun bindExternalSpace(impl: AndroidExternalSpace): ExternalSpace
}
