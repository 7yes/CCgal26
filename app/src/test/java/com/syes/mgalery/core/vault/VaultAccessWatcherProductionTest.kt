package com.syes.mgalery.core.vault

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.annotation.ExperimentalCoilApi
import coil3.memory.MemoryCache
import coil3.request.SuccessResult
import com.syes.mgalery.core.image.FakeVaultReader
import com.syes.mgalery.core.image.imageBytes
import com.syes.mgalery.core.image.vaultLoader
import com.syes.mgalery.core.image.vaultRequest
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeLockRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The PRODUCTION wiring: the public [VaultAccessWatcher] constructor Hilt uses, its real
 * [VaultAccess], and its clear lambda, which reaches the loader through [SingletonImageLoader]
 * (what `VeilApp.newImageLoader` feeds). `VeilApp` itself is a Hilt application and cannot be
 * instantiated in a JVM test, so its builder chain is covered by `VaultImageFetcherTest` (components)
 * and by the device checks of plan Task 25 (`diskCache(null)` is not observable here).
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalCoilApi::class, DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VaultAccessWatcherProductionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reader = FakeVaultReader()
    private val loader = vaultLoader(context, reader)
    private val lock = FakeLockRepository()
    private val keys = KeysSession()
    private val scope = TestScope(UnconfinedTestDispatcher())

    @After
    fun tearDown() = SingletonImageLoader.reset()

    @Test
    fun `a lock clears the singleton loader's memory cache through the production watcher`() {
        SingletonImageLoader.setUnsafe(loader)
        reader.thumbs[-5] = imageBytes(16, 16)
        lock.set(LockState.UNLOCKED)
        VaultAccessWatcher(VaultAccess(lock, keys, scope), scope, context).start()
        val cache = loader.memoryCache!!
        val result =
            runBlocking { loader.execute(vaultRequest(context, "veil-vault://thumbs/-5", "k")) }
        assertTrue(result is SuccessResult)
        assertNotNull(cache[MemoryCache.Key("k")])

        lock.set(LockState.LOCKED)

        assertNull(cache[MemoryCache.Key("k")])
        assertTrue(cache.keys.isEmpty())
    }

    @Test
    fun `opening the Keys gate keeps the cache while Veil locks`() {
        SingletonImageLoader.setUnsafe(loader)
        reader.thumbs[-5] = imageBytes(16, 16)
        lock.set(LockState.UNLOCKED)
        VaultAccessWatcher(VaultAccess(lock, keys, scope), scope, context).start()
        val cache = loader.memoryCache!!
        runBlocking { loader.execute(vaultRequest(context, "veil-vault://thumbs/-5", "k")) }

        keys.open()
        lock.set(LockState.LOCKED)

        assertNotNull("the gate is still open through the Keys gate", cache[MemoryCache.Key("k")])
    }
}
