package com.syes.mgalery.core.image

import com.syes.mgalery.core.privacy.isPrivate
import com.syes.mgalery.domain.testing.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultUriTest {
    @Test
    fun `an item uri maps to its thumbnail uri`() {
        assertEquals("veil-vault://thumbs/-5", vaultThumbnailUri("veil-vault://items/-5"))
        assertEquals("veil-vault://thumbs/-123456", vaultThumbnailUri("veil-vault://items/-123456"))
    }

    @Test
    fun `media store uris have no vault thumbnail`() {
        assertNull(vaultThumbnailUri("content://media/external_primary/images/media/42"))
        assertNull(vaultThumbnailUri("content://media/external_primary/video/media/42"))
        assertNull(vaultThumbnailUri(""))
    }

    @Test
    fun `a thumbnail uri and malformed uris map to null`() {
        assertNull(vaultThumbnailUri("veil-vault://thumbs/-5"))
        assertNull(vaultThumbnailUri("veil-vault://items/"))
        assertNull(vaultThumbnailUri("veil-vault://items/abc"))
        assertNull(vaultThumbnailUri("veil-vault://items/-5/extra"))
        assertNull(vaultThumbnailUri("veil-vault://items/-5?x=1"))
        assertNull(vaultThumbnailUri("veil-vault://other/-5"))
        assertNull(vaultThumbnailUri("veil-vault:items/-5"))
        assertNull(vaultThumbnailUri(" veil-vault://items/-5"))
        assertNull(vaultThumbnailUri("veil-vault://items/99999999999999999999"))
    }

    @Test
    fun `parse tells kinds apart`() {
        assertEquals(VaultRef(VaultKind.Item, -7), parseVaultUri("veil-vault://items/-7"))
        assertEquals(VaultRef(VaultKind.Thumb, -7), parseVaultUri("veil-vault://thumbs/-7"))
        assertNull(parseVaultUri("content://media/external/images/media/7"))
        assertTrue(isVaultUri("veil-vault://thumbs/-7"))
        assertFalse(isVaultUri("content://media/external/images/media/7"))
    }

    @Test
    fun `vault uris are never video uris`() {
        assertFalse(isVideoUri("veil-vault://items/-5"))
        assertFalse(isVideoUri("veil-vault://thumbs/-5"))
        assertFalse(isVideoUri(""))
    }

    @Test
    fun `video uris of media store are unaffected`() {
        assertTrue(isVideoUri("content://media/external/video/media/42"))
        assertFalse(isVideoUri("content://media/external/images/media/42"))
    }

    @Test
    fun `memory cache keys work for negative ids`() {
        assertEquals("thumb--5", thumbnailCacheKey(-5))
        assertEquals("thumb-5", thumbnailCacheKey(5))
    }

    @Test
    fun `a vault item is private even without a private tag`() {
        assertTrue(mediaItem(-5, isVault = true).isPrivate)
        assertTrue(mediaItem(5).copy(hasPrivateTags = true).isPrivate)
        assertFalse(mediaItem(5).isPrivate)
    }
}
