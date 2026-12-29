package com.syes.mgalery.core.privacy

import com.syes.mgalery.domain.testing.mediaItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grid's lock badge and the Veil lock hiding both use [isPrivate]. */
class PrivateMediaTest {
    @Test
    fun `a plain item is not private`() {
        assertFalse(mediaItem(1).isPrivate)
    }

    @Test
    fun `a vault item is private even without a private tag`() {
        assertTrue(mediaItem(-1, isVault = true).isPrivate)
    }

    @Test
    fun `a privately tagged item is private`() {
        assertTrue(mediaItem(1).copy(hasPrivateTags = true).isPrivate)
    }

    @Test
    fun `vault ids are the negative ones`() {
        assertTrue(isVaultId(-1))
        assertFalse(isVaultId(0))
        assertFalse(isVaultId(42))
    }
}
