package com.syes.mgalery.data.media

import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.vaultMediaEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaMappersTest {

    @Test
    fun `a vault entity maps to a vault item`() {
        val item = vaultMediaEntity(-3).toDomain(isFavorite = false)

        assertTrue(item.isVault)
        assertTrue(item.uri.startsWith("veil-vault://"))
    }

    @Test
    fun `a regular entity maps to a non-vault item`() {
        assertFalse(mediaEntity(3).toDomain(isFavorite = false).isVault)
    }
}
