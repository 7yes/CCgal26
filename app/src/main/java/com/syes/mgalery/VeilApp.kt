package com.syes.mgalery

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import com.syes.mgalery.core.image.MediaThumbnailFetcher
import com.syes.mgalery.core.image.MediaThumbnailKeyer
import com.syes.mgalery.core.sync.MediaSyncObserver
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class VeilApp :
    Application(),
    SingletonImageLoader.Factory {

    @Inject
    lateinit var mediaSyncObserver: MediaSyncObserver

    override fun onCreate() {
        super.onCreate()
        ProcessLifecycleOwner.get().lifecycle.addObserver(mediaSyncObserver)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(MediaThumbnailKeyer())
                add(MediaThumbnailFetcher.Factory())
            }
            // Private photos must never be copied into the app's cache dir (spec 3.4);
            // thumbnails come from MediaStore and the memory cache.
            .diskCache(null)
            .crossfade(true)
            .build()
}
