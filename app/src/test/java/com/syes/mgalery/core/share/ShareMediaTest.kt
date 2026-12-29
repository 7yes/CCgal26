package com.syes.mgalery.core.share

import android.app.Activity
import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.domain.model.ShareItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ShareMediaTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val first = ShareItem("content://media/external_primary/images/media/1", "image/jpeg")
    private val second = ShareItem("content://media/external_primary/images/media/2", "image/png")
    private val video = ShareItem("content://media/external_primary/video/media/3", "video/mp4")

    @Test
    fun `one item uses ACTION_SEND with its exact mime type and a read grant`() {
        val send = shareMediaIntent(listOf(first)).target()

        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("image/jpeg", send.type)
        assertEquals(
            first.uri.toUri(),
            send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun `a vault uri never reaches an intent`() {
        val vault = ShareItem("veil-vault://items/-3", "image/jpeg")

        val one = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            shareMediaIntent(listOf(vault))
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            shareMediaIntent(listOf(first, vault))
        }
        // The message names no item.
        assertTrue(one.message!!.none { it.isDigit() })
    }

    @Test
    fun `the Sharesheet helper reports a vault uri as failed and starts nothing`() {
        val vault = ShareItem("veil-vault://items/-3", "image/jpeg")

        assertEquals(ShareResult.FAILED, context.shareMedia(listOf(vault)))
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    fun `one video is sent as its own type`() {
        assertEquals("video/mp4", shareMediaIntent(listOf(video)).target().type)
    }

    @Test
    fun `the clip carries the item's mime type`() {
        val clip = checkNotNull(shareMediaIntent(listOf(first)).target().clipData)

        assertEquals("image/jpeg", clip.description.getMimeType(0))
        assertEquals(1, clip.itemCount)
        assertEquals(first.uri.toUri(), clip.getItemAt(0).uri)
    }

    @Test
    fun `several items use ACTION_SEND_MULTIPLE with every uri in the clip`() {
        val send = shareMediaIntent(listOf(first, second)).target()

        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertEquals("image/*", send.type)
        assertEquals(
            listOf(first.uri.toUri(), second.uri.toUri()),
            send.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
        assertEquals(2, send.clipData?.itemCount)
    }

    @Test
    fun `a mixed selection is typed any and the clip lists each distinct type`() {
        val send = shareMediaIntent(listOf(first, video, second, video)).target()

        assertEquals("*/*", send.type)
        val description = checkNotNull(send.clipData).description
        assertEquals(
            listOf("image/jpeg", "video/mp4", "image/png"),
            List(description.mimeTypeCount) { description.getMimeType(it) },
        )
    }

    @Test
    fun `same exact type keeps it`() {
        assertEquals("image/jpeg", shareMimeType(listOf(first, first.copy(uri = "content://2"))))
        assertEquals("video/mp4", shareMimeType(listOf(video, video.copy(uri = "content://2"))))
    }

    @Test
    fun `different image types collapse to image any`() {
        assertEquals("image/*", shareMimeType(listOf(first, second)))
    }

    @Test
    fun `different video types collapse to video any`() {
        assertEquals("video/*", shareMimeType(listOf(video, video.copy(mimeType = "video/webm"))))
    }

    @Test
    fun `images mixed with videos are typed any`() {
        assertEquals("*/*", shareMimeType(listOf(first, video)))
    }

    @Test
    fun `a blank mime type falls back to any`() {
        assertEquals("*/*", shareMimeType(listOf(first.copy(mimeType = ""))))
        assertEquals("*/*", shareMimeType(listOf(first, second.copy(mimeType = "  "))))
        assertEquals("*/*", shareMimeType(listOf(first, video.copy(mimeType = ""))))
    }

    @Test
    fun `nothing at all is typed any`() {
        assertEquals("*/*", shareMimeType(emptyList()))
    }

    @Test
    fun `clip types are distinct and blanks become any`() {
        assertArrayEquals(
            arrayOf("image/jpeg", "video/mp4", "*/*"),
            shareMimeTypes(listOf(first, video, first, video.copy(mimeType = ""))),
        )
    }

    @Test
    fun `sharing opens the Sharesheet`() {
        // As in the app, from an Activity: an application context would need NEW_TASK.
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        assertEquals(ShareResult.SHARED, activity.shareMedia(listOf(first)))

        assertEquals(Intent.ACTION_CHOOSER, shadowOf(activity).nextStartedActivity?.action)
    }

    @Test
    fun `nothing to share opens nothing`() {
        assertEquals(ShareResult.NOTHING, context.shareMedia(emptyList()))

        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    fun `too many items are refused before they reach the Sharesheet`() {
        val items = List(MAX_SHARE_COUNT + 1) {
            ShareItem("content://media/external_primary/images/media/$it", "image/jpeg")
        }

        assertEquals(ShareResult.TOO_MANY, context.shareMedia(items))
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    fun `a Sharesheet that fails to open is reported, not thrown`() {
        // What a TransactionTooLargeException looks like from startActivity.
        val failing = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent?) =
                throw RuntimeException("Failure from system")
        }

        assertEquals(ShareResult.FAILED, failing.shareMedia(listOf(first)))
    }

    /** The Sharesheet wraps the real intent. */
    private fun Intent.target(): Intent {
        assertEquals(Intent.ACTION_CHOOSER, action)
        return checkNotNull(getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
    }
}
