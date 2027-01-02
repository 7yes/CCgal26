package com.syes.mgalery.core.image

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import com.syes.mgalery.core.vault.VaultAccessWatcher
import com.syes.mgalery.data.vault.VaultLockedException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VaultLockCacheTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reader = FakeVaultReader()
    private val loader = vaultLoader(context, reader)
    private val gate = MutableStateFlow(true)

    private fun execute(data: String, key: String) =
        runBlocking { loader.execute(vaultRequest(context, data, key)) }

    @Test
    fun `a lock clears the decrypted bitmaps and a new request then fails closed`() {
        reader.thumbs[-5] = imageBytes(16, 16)
        reader.items[-5] = imageBytes(16, 16)
        VaultAccessWatcher(gate, TestScope(UnconfinedTestDispatcher()), {
            loader.memoryCache?.clear()
        })
            .start()
        val cache = loader.memoryCache!!

        assertTrue(execute("veil-vault://thumbs/-5", "thumb--5") is SuccessResult)
        assertTrue(execute("veil-vault://items/-5", "veil-vault://items/-5") is SuccessResult)
        assertNotNull(cache[MemoryCache.Key("thumb--5")])
        assertEquals(2, cache.keys.size)
        // A cached image is served without asking the reader again.
        assertTrue(execute("veil-vault://thumbs/-5", "thumb--5") is SuccessResult)
        assertEquals(1, reader.thumbnailCalls.get())

        reader.open = false
        gate.value = false

        assertNull(cache[MemoryCache.Key("thumb--5")])
        assertTrue(cache.keys.isEmpty())
        val thumb = execute("veil-vault://thumbs/-5", "thumb--5")
        val item = execute("veil-vault://items/-5", "veil-vault://items/-5")
        assertTrue(thumb is ErrorResult && thumb.throwable is VaultLockedException)
        assertTrue(item is ErrorResult && item.throwable is VaultLockedException)
        assertTrue(cache.keys.isEmpty())
    }

    @Test
    fun `after the gate reopens the image loads again`() {
        reader.thumbs[-5] = imageBytes(16, 16)
        VaultAccessWatcher(gate, TestScope(UnconfinedTestDispatcher()), {
            loader.memoryCache?.clear()
        })
            .start()
        reader.open = false
        gate.value = false
        assertTrue(execute("veil-vault://thumbs/-5", "k") is ErrorResult)

        reader.open = true
        gate.value = true

        assertTrue(execute("veil-vault://thumbs/-5", "k") is SuccessResult)
    }
}
