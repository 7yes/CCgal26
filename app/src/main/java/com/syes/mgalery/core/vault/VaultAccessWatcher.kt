package com.syes.mgalery.core.vault

import android.content.Context
import coil3.SingletonImageLoader
import com.syes.mgalery.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Clears Coil's memory cache when the vault gate goes from open to closed, so decrypted bitmaps
 * never survive a lock. Started once from `VeilApp.onCreate`.
 */
@Singleton
class VaultAccessWatcher internal constructor(
    private val isOpen: Flow<Boolean>,
    private val scope: CoroutineScope,
    private val clearImageCache: () -> Unit,
) {
    @Inject
    constructor(
        access: VaultAccess,
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
    ) : this(access.isOpenFlow, scope, { SingletonImageLoader.get(context).memoryCache?.clear() })

    fun start() {
        scope.launch {
            var wasOpen: Boolean? = null
            isOpen.distinctUntilChanged().collect { open ->
                if (wasOpen == true && !open) clearImageCache()
                wasOpen = open
            }
        }
    }
}
