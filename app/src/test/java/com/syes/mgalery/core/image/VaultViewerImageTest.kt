package com.syes.mgalery.core.image

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The viewer's Telephoto image, through the vault loader: no crash, no leftover open channel, nothing on disk. */
@OptIn(coil3.annotation.DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VaultViewerImageTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reader = FakeVaultReader()

    @After
    fun resetLoader() {
        SingletonImageLoader.reset()
    }

    @Test
    fun `the zoomable viewer loads a vault photo and closes its channel`() {
        reader.items[-5] = imageBytes(64, 48)
        SingletonImageLoader.setUnsafe(vaultLoader(context, reader))
        val files = listOf(context.cacheDir, context.filesDir, context.noBackupFilesDir)
            .associateWith { it.walkTopDown().count() }

        compose.setContent {
            ZoomableAsyncImage(
                model = ImageRequest.Builder(context)
                    .data("veil-vault://items/-5")
                    .placeholderMemoryCacheKey(thumbnailCacheKey(-5))
                    .build(),
                contentDescription = null,
                modifier = Modifier.size(100.dp),
            )
        }
        // Telephoto's resolver may load twice (it retries when it cannot subsample): wait for the
        // first load, let a retry start, then every channel opened must end up closed.
        compose.waitUntil(WAIT_MS) { allClosed(requireAny = true) }
        Thread.sleep(SETTLE_MS)
        compose.waitUntil(WAIT_MS) { allClosed(requireAny = false) }

        assertTrue("the item was never opened", reader.openItemCalls.get() >= 1)
        assertTrue(reader.channels.all { it.closed })
        assertEquals(files, files.keys.associateWith { it.walkTopDown().count() })
    }

    private fun allClosed(requireAny: Boolean): Boolean = synchronized(reader.channels) {
        (!requireAny || reader.channels.isNotEmpty()) && reader.channels.all { it.closed }
    }

    private companion object {
        const val WAIT_MS = 10_000L
        const val SETTLE_MS = 1_000L
    }
}
