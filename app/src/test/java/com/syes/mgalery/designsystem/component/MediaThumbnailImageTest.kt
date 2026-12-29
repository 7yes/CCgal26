package com.syes.mgalery.designsystem.component

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import com.syes.mgalery.core.image.MediaThumbnail
import com.syes.mgalery.core.image.RecordingInterceptor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(coil3.annotation.DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MediaThumbnailImageTest {
    @get:Rule
    val compose = createComposeRule()

    private val recorder = RecordingInterceptor()

    @After
    fun resetLoader() {
        SingletonImageLoader.reset()
    }

    private fun show(uri: String, key: String?) {
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(RuntimeEnvironment.getApplication())
                .components { add(recorder) }
                .build(),
        )
        compose.setContent {
            MediaThumbnailImage(
                uri = uri,
                contentDescription = null,
                modifier = Modifier.size(50.dp),
                memoryCacheKey = key,
            )
        }
        compose.waitForIdle()
        // The loader answers on a background dispatcher; give it a moment.
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (recorder.requests.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_MS)
            compose.waitForIdle()
        }
    }

    @Test
    fun `a vault photo asks for its encrypted thumbnail`() {
        show("veil-vault://items/-5", "thumb--5")

        val request = recorder.requests.first()
        assertEquals("veil-vault://thumbs/-5", request.data)
        assertEquals(CachePolicy.DISABLED, request.diskCachePolicy)
    }

    @Test
    fun `a vault video also asks for its thumbnail not a video frame`() {
        show("veil-vault://items/-6", "thumb--6")

        assertEquals("veil-vault://thumbs/-6", recorder.requests.first().data)
    }

    @Test
    fun `a media store photo keeps the media store thumbnail path`() {
        show("content://media/external/images/media/42", "thumb-42")

        val data = recorder.requests.first().data
        assertTrue(data.toString(), data is MediaThumbnail)
        assertEquals("content://media/external/images/media/42", (data as MediaThumbnail).uri)
    }

    @Test
    fun `a media store video keeps the video frame path`() {
        show("content://media/external/video/media/42", "thumb-42")

        assertEquals("content://media/external/video/media/42", recorder.requests.first().data)
    }

    private companion object {
        const val WAIT_MS = 5_000L
        const val POLL_MS = 50L
    }
}
