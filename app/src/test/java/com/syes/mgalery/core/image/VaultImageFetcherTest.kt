package com.syes.mgalery.core.image

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.toUri
import com.syes.mgalery.data.vault.VaultItemMissingException
import com.syes.mgalery.data.vault.VaultLockedException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VaultImageFetcherTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reader = FakeVaultReader()
    private val loader: ImageLoader = vaultLoader(context, reader)

    private fun load(data: Any, key: String? = null): ImageResult = runBlocking {
        loader.execute(vaultRequest(context, data, key))
    }

    private fun success(result: ImageResult): SuccessResult {
        assertTrue("expected success but was $result", result is SuccessResult)
        return result as SuccessResult
    }

    private fun failure(result: ImageResult): Throwable {
        assertTrue("expected an error but was $result", result is ErrorResult)
        return (result as ErrorResult).throwable
    }

    @Test
    fun `an item decodes at its full size from a streaming source`() {
        reader.items[-5] = imageBytes(width = 64, height = 48)

        val image = success(load("veil-vault://items/-5")).image

        assertEquals(64, image.width)
        assertEquals(48, image.height)
        assertEquals(1, reader.openItemCalls.get())
        assertEquals(0, reader.thumbnailCalls.get())
    }

    @Test
    fun `an item is read incrementally never as one buffer`() {
        val bytes = imageBytes(width = 600, height = 600, png = true)
        assertTrue("fixture must be larger than a read chunk", bytes.size > 64 * 1024)
        reader.items[-5] = bytes

        success(load("veil-vault://items/-5"))

        val channel = reader.channels.single()
        assertTrue("reads=${channel.reads}", channel.reads > 1)
        assertTrue("largest read=${channel.maxRequest}", channel.maxRequest < bytes.size)
    }

    @Test
    fun `an item reports a local data source`() {
        reader.items[-5] = imageBytes(8, 8)

        assertEquals(DataSource.DISK, success(load("veil-vault://items/-5")).dataSource)
    }

    @Test
    fun `a thumbnail decodes from memory`() {
        reader.thumbs[-5] = imageBytes(width = 32, height = 24)

        val result = success(load("veil-vault://thumbs/-5"))

        assertEquals(32, result.image.width)
        assertEquals(24, result.image.height)
        assertEquals(DataSource.MEMORY, result.dataSource)
        assertEquals(1, reader.thumbnailCalls.get())
        assertEquals(0, reader.openItemCalls.get())
    }

    @Test
    fun `a string a coil uri and an android uri are all handled`() {
        reader.items[-5] = imageBytes(10, 10)

        val asString = success(load("veil-vault://items/-5")).image.width
        val asCoil = success(load("veil-vault://items/-5".toUri())).image.width
        val asAndroid = success(load(android.net.Uri.parse("veil-vault://items/-5"))).image.width

        assertEquals(listOf(10, 10, 10), listOf(asString, asCoil, asAndroid))
    }

    @Test
    fun `exif orientation is applied to a decrypted item`() {
        reader.items[-5] = jpegWithOrientation(
            width = 40,
            height = 20,
            orientation = android.media.ExifInterface.ORIENTATION_ROTATE_90,
            dir = temp.root,
        )

        val image = success(load("veil-vault://items/-5")).image

        assertEquals(20, image.width)
        assertEquals(40, image.height)
    }

    @Test
    fun `a missing thumbnail is an error the ui shows as a placeholder`() {
        reader.thumbs[-5] = null

        val error = failure(load("veil-vault://thumbs/-5"))

        assertTrue(error.toString(), error is java.io.IOException)
    }

    @Test
    fun `a locked vault is an error carrying the locked exception`() {
        reader.items[-5] = imageBytes(8, 8)
        reader.thumbs[-5] = imageBytes(8, 8)
        reader.open = false

        assertTrue(failure(load("veil-vault://items/-5")) is VaultLockedException)
        assertTrue(failure(load("veil-vault://thumbs/-5")) is VaultLockedException)
    }

    @Test
    fun `a missing item is an error and nothing crashes`() {
        assertTrue(failure(load("veil-vault://items/-9")) is VaultItemMissingException)
        assertTrue(failure(load("veil-vault://thumbs/-9")) is VaultItemMissingException)
    }

    @Test
    fun `an item that fails to decrypt is an error and its channel is closed`() {
        reader.items[-5] = imageBytes(16, 16)
        reader.readFailure = java.io.IOException("authentication failed")

        failure(load("veil-vault://items/-5"))

        assertTrue(reader.channels.single().closed)
    }

    @Test
    fun `the channel is closed after a successful load`() {
        reader.items[-5] = imageBytes(16, 16)

        success(load("veil-vault://items/-5"))

        assertTrue(reader.channels.single().closed)
    }

    @Test
    fun `cancelling a load mid read closes the channel`() {
        reader.items[-5] = imageBytes(16, 16)
        reader.blockFirstRead = CountDownLatch(1)
        reader.readStarted = CountDownLatch(1)

        runBlocking {
            val job = async(start = CoroutineStart.UNDISPATCHED) {
                loader.execute(vaultRequest(context, "veil-vault://items/-5"))
            }
            val started = withContext(Dispatchers.IO) {
                reader.readStarted!!.await(10, TimeUnit.SECONDS)
            }
            assertTrue("the decoder never started reading", started)
            withTimeout(WAIT_MS) { job.cancelAndJoin() }
        }

        assertTrue(reader.channels.single().closed)
    }

    @Test
    fun `vault requests never reach a disk cache whoever built them`() {
        reader.thumbs[-5] = imageBytes(8, 8)
        val spy = SpyInterceptor()
        val spied = vaultLoader(context, reader) { add(spy) }

        for (policy in CachePolicy.entries) {
            runBlocking {
                spied.execute(
                    vaultRequest(context, "veil-vault://thumbs/-5").newBuilder()
                        .diskCachePolicy(policy)
                        .build(),
                )
            }
            assertEquals(CachePolicy.DISABLED, spy.seen!!.diskCachePolicy)
        }
    }

    @Test
    fun `other requests keep their disk cache policy`() {
        val spy = SpyInterceptor()
        val spied = vaultLoader(context, reader) { add(spy) }

        runBlocking {
            spied.execute(
                vaultRequest(context, "content://media/external/images/media/1").newBuilder()
                    .diskCachePolicy(CachePolicy.READ_ONLY)
                    .build(),
            )
        }

        assertNotNull(spy.seen)
        assertFalse(spy.seen!!.diskCachePolicy == CachePolicy.DISABLED)
    }

    @Test
    fun `malformed vault uris are errors not crashes`() {
        for (uri in listOf(
            "veil-vault://items/abc",
            "veil-vault://other/1",
            "veil-vault://items/",
        )) {
            assertTrue(uri, load(uri) is ErrorResult)
        }
        assertEquals(0, reader.openItemCalls.get() + reader.thumbnailCalls.get())
    }

    private companion object {
        const val WAIT_MS = 15_000L
    }
}
