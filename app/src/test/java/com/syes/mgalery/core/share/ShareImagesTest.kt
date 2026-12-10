package com.syes.mgalery.core.share

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ShareImagesTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val first = "content://media/external_primary/images/media/1".toUri()
    private val second = "content://media/external_primary/images/media/2".toUri()

    @Test
    fun `one picture uses ACTION_SEND with a read grant`() {
        val send = shareImagesIntent(listOf(first)).target()

        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("image/*", send.type)
        assertEquals(first, send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun `the clip carries the picture as an image`() {
        val clip = checkNotNull(shareImagesIntent(listOf(first)).target().clipData)

        assertEquals("image/*", clip.description.getMimeType(0))
        assertEquals(1, clip.itemCount)
        assertEquals(first, clip.getItemAt(0).uri)
    }

    @Test
    fun `several pictures use ACTION_SEND_MULTIPLE with every uri in the clip`() {
        val send = shareImagesIntent(listOf(first, second)).target()

        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertEquals(
            listOf(first, second),
            send.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
        assertEquals(2, send.clipData?.itemCount)
    }

    @Test
    fun `sharing opens the Sharesheet`() {
        assertEquals(ShareResult.SHARED, context.shareImages(listOf(first.toString())))

        assertEquals(Intent.ACTION_CHOOSER, shadowOf(context).nextStartedActivity?.action)
    }

    @Test
    fun `nothing to share opens nothing`() {
        assertEquals(ShareResult.NOTHING, context.shareImages(emptyList()))

        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    fun `too many pictures are refused before they reach the Sharesheet`() {
        val uris = List(MAX_SHARE_COUNT + 1) { "content://media/external_primary/images/media/$it" }

        assertEquals(ShareResult.TOO_MANY, context.shareImages(uris))
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    fun `a Sharesheet that fails to open is reported, not thrown`() {
        // What a TransactionTooLargeException looks like from startActivity.
        val failing = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent?) =
                throw RuntimeException("Failure from system")
        }

        assertEquals(ShareResult.FAILED, failing.shareImages(listOf(first.toString())))
    }

    /** The Sharesheet wraps the real intent. */
    private fun Intent.target(): Intent {
        assertEquals(Intent.ACTION_CHOOSER, action)
        return checkNotNull(getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
    }
}
