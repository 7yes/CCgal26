package com.syes.mgalery.data.access

import com.syes.mgalery.domain.model.MediaAccess
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaAccessMappingTest {

    @Test
    fun `every combination of images, videos and user selected maps to the expected access`() {
        // images, videos, userSelected -> access
        val expected = listOf(
            listOf(false, false, false) to MediaAccess.NONE,
            listOf(false, false, true) to MediaAccess.PARTIAL,
            listOf(true, false, false) to MediaAccess.PARTIAL,
            listOf(true, false, true) to MediaAccess.PARTIAL,
            listOf(false, true, false) to MediaAccess.PARTIAL,
            listOf(false, true, true) to MediaAccess.PARTIAL,
            listOf(true, true, false) to MediaAccess.FULL,
            listOf(true, true, true) to MediaAccess.FULL,
        )
        expected.forEach { (grants, access) ->
            assertEquals(
                "images=${grants[0]} videos=${grants[1]} userSelected=${grants[2]}",
                access,
                mediaAccessOf(images = grants[0], videos = grants[1], userSelected = grants[2]),
            )
        }
    }
}
