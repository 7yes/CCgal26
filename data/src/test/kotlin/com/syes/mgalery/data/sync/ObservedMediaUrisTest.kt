package com.syes.mgalery.data.sync

import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ObservedMediaUrisTest {

    @Test
    fun `observes the Images and Video collections only`() {
        assertEquals(
            listOf(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            ),
            observedMediaUris(),
        )
    }

    @Test
    fun `leaves out the Files collection that audio and documents also change`() {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        assertFalse(files in observedMediaUris())
    }
}
