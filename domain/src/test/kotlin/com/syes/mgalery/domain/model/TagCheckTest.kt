package com.syes.mgalery.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TagCheckTest {

    @Test
    fun `all, some or none of the pictures carry the tag`() {
        assertEquals(TagCheck.NONE, TagCheck.of(tagged = 0, total = 3))
        assertEquals(TagCheck.SOME, TagCheck.of(tagged = 1, total = 3))
        assertEquals(TagCheck.ALL, TagCheck.of(tagged = 3, total = 3))
    }

    @Test
    fun `no pictures means none`() {
        assertEquals(TagCheck.NONE, TagCheck.of(tagged = 0, total = 0))
    }
}
