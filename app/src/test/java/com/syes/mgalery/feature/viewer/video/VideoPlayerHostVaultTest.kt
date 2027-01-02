package com.syes.mgalery.feature.viewer.video

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.core.media.SpyReader
import com.syes.mgalery.core.media.VaultPlayback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val VAULT_URI = "veil-vault://items/-5"
private const val PLAIN_URI = "content://media/external/video/media/7"
private const val WAIT_MS = 15_000L

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VideoPlayerHostVaultTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reader = SpyReader().apply { items[-5] = ByteArray(4096) { it.toByte() } }
    private val gate = MutableStateFlow(true)
    private val host = VideoPlayerHost(VideoSession(), VaultPlayback(reader, gate))

    @After
    fun tearDown() = host.release()

    /**
     * Waits for the player's loader thread (a real thread) while draining the main looper. WAIT_MS is
     * only the failure bound: every wait ends the moment its condition holds.
     */
    private fun waitUntil(condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            Thread.sleep(20)
        }
        return condition()
    }

    @Test
    fun `a vault video gets its mime type and reads through the vault data source`() {
        host.acquire(context, -5, VAULT_URI, covered = false, mimeType = "video/mp4")

        val item = host.playerFor(-5)?.currentMediaItem
        assertEquals(VAULT_URI, item?.localConfiguration?.uri.toString())
        assertEquals("video/mp4", item?.localConfiguration?.mimeType)
        // Only our data source can open this scheme: the reader is reached from the loader thread.
        assertTrue("the vault reader was never asked", waitUntil { reader.openCalls.get() > 0 })
    }

    @Test
    fun `a plain video keeps the plain media item and never touches the reader`() {
        host.acquire(context, 7, PLAIN_URI, covered = false, mimeType = "video/mp4")

        val item = host.playerFor(7)?.currentMediaItem
        assertEquals(PLAIN_URI, item?.localConfiguration?.uri.toString())
        assertNull(item?.localConfiguration?.mimeType)

        // No sleeping: a vault video acquired next is the positive control. Once ITS loader has
        // reached the reader the loaders are demonstrably running, and the reader was asked for the
        // vault item only (a plain uri can only ever be opened by the platform's own sources).
        host.acquire(context, -5, VAULT_URI, covered = false, mimeType = "video/mp4")
        assertTrue("the control never reached the reader", waitUntil { reader.attempts.get() > 0 })
        assertEquals(setOf(-5L), reader.requestedIds.toSet())
    }

    @Test
    fun `the vault media item carries the mime type and plain items do not`() {
        assertEquals(
            "video/x-matroska",
            videoMediaItem(VAULT_URI, "video/x-matroska").localConfiguration?.mimeType,
        )
        assertNull(videoMediaItem(VAULT_URI, null).localConfiguration?.mimeType)
        assertEquals(
            MediaItem.fromUri(PLAIN_URI).localConfiguration?.uri,
            videoMediaItem(PLAIN_URI, "video/mp4").localConfiguration?.uri,
        )
        assertNull(videoMediaItem(PLAIN_URI, "video/mp4").localConfiguration?.mimeType)
    }

    @Test
    fun `the player is released when the vault gate closes`() = runBlocking {
        host.acquire(context, -5, VAULT_URI, covered = false, mimeType = "video/mp4")
        val player = host.player
        assertNotNull(player)
        val watcher = launch(Dispatchers.Unconfined) { host.watchVaultGate() }

        gate.value = false

        assertNull(host.player)
        assertNull(host.playerFor(-5))
        watcher.cancel()
    }

    @Test
    fun `a plain video survives the vault gate closing`() = runBlocking {
        host.acquire(context, 7, PLAIN_URI, covered = false, mimeType = "video/mp4")
        val watcher = launch(Dispatchers.Unconfined) { host.watchVaultGate() }

        gate.value = false

        assertNotNull(host.player)
        watcher.cancel()
    }

    @Test
    fun `an open while the gate is closed fails, and retry reaches the reader after unlock`() {
        // (The error state itself follows Media3's load-retry backoff, which Robolectric's frozen
        // clock never lets elapse; here we prove the failed open and the retry.)
        gate.value = false
        reader.open = false
        host.acquire(context, -5, VAULT_URI, covered = false, mimeType = "video/mp4")
        // The loader did reach the reader, and the closed gate refused it (no channel was opened).
        assertTrue("the open never reached the reader", waitUntil { reader.attempts.get() > 0 })
        assertEquals(0, reader.openCalls.get())

        gate.value = true
        reader.open = true
        host.retry()

        assertTrue("retry never reached the reader", waitUntil { reader.openCalls.get() > 0 })
    }
}
