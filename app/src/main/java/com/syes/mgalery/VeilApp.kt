package com.syes.mgalery

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.syes.mgalery.core.image.MediaThumbnailFetcher
import com.syes.mgalery.core.image.MediaThumbnailKeyer
import com.syes.mgalery.core.image.addVaultComponents
import com.syes.mgalery.core.sync.MediaSyncObserver
import com.syes.mgalery.core.trash.AutoEmptyCoordinator
import com.syes.mgalery.core.vault.VaultAccessWatcher
import com.syes.mgalery.core.vault.VaultMoveRecovery
import com.syes.mgalery.data.vault.VaultContentReader
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers

@HiltAndroidApp
class VeilApp :
    Application(),
    SingletonImageLoader.Factory,
    Configuration.Provider {

    @Inject
    lateinit var mediaSyncObserver: MediaSyncObserver

    @Inject
    lateinit var autoEmptyCoordinator: AutoEmptyCoordinator

    @Inject
    lateinit var vaultMoveRecovery: VaultMoveRecovery

    @Inject
    lateinit var vaultAccessWatcher: VaultAccessWatcher

    @Inject
    lateinit var vaultContentReader: VaultContentReader

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /** WorkManager is initialized on demand with Hilt's factory (the default initializer is removed in the manifest). */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        ProcessLifecycleOwner.get().lifecycle.run {
            addObserver(mediaSyncObserver)
            addObserver(autoEmptyCoordinator)
        }
        // A move the process death interrupted resumes by itself.
        vaultMoveRecovery.start()
        // Decrypted bitmaps never survive a lock.
        vaultAccessWatcher.start()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(MediaThumbnailKeyer())
                add(MediaThumbnailFetcher.Factory())
                add(VideoFrameDecoder.Factory())
                // Encrypted vault photos and thumbnails: decrypted in memory, never on disk.
                addVaultComponents(vaultContentReader)
            }
            // Frame extraction is heavy; at most two run at once so scrolling a video-heavy grid stays smooth.
            .decoderCoroutineContext(Dispatchers.IO.limitedParallelism(VIDEO_DECODE_PARALLELISM))
            // Private photos must never be copied into the app's cache dir (spec 3.4);
            // thumbnails come from MediaStore and the memory cache.
            .diskCache(null)
            .crossfade(true)
            .build()

    private companion object {
        const val VIDEO_DECODE_PARALLELISM = 2
    }
}
