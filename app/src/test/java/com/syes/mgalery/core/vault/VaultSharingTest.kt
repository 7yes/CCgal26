package com.syes.mgalery.core.vault

import com.syes.mgalery.data.vault.VaultShareResult
import com.syes.mgalery.domain.model.ShareItem
import com.syes.mgalery.testing.FakeVaultShareGrants
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultSharingTest {
    private val grants = FakeVaultShareGrants()
    private val sharing = VaultSharing(grants)

    private val photo = ShareItem("content://media/external_primary/images/media/1", "image/jpeg")
    private val video = ShareItem("content://media/external_primary/video/media/2", "video/mp4")
    private val vaultA = ShareItem("veil-vault://items/-3", "image/jpeg")
    private val vaultB = ShareItem("veil-vault://items/-9", "video/mp4")

    @Test
    fun `an ordinary selection is returned as it is and asks the vault nothing`() = runTest {
        val items = listOf(photo, video)

        assertEquals(VaultSharePreparation.Ready(items), sharing.prepare(items))
        assertTrue(grants.calls.isEmpty())
    }

    @Test
    fun `vault items are swapped for provider uris in place, ordinary ones stay`() = runTest {
        grants.mimeType = "image/heic"

        val prepared = sharing.prepare(listOf(photo, vaultA, video, vaultB))

        assertEquals(
            VaultSharePreparation.Ready(
                listOf(
                    photo,
                    ShareItem(FakeVaultShareGrants.uriOf(-3), "image/heic"),
                    video,
                    ShareItem(FakeVaultShareGrants.uriOf(-9), "image/heic"),
                ),
            ),
            prepared,
        )
        assertEquals(listOf(listOf(-3L, -9L)), grants.calls)
    }

    @Test
    fun `the real mime type of the encrypted metadata replaces the index one`() = runTest {
        grants.mimeType = "video/quicktime"

        val prepared = sharing.prepare(listOf(vaultA)) as VaultSharePreparation.Ready

        assertEquals("video/quicktime", prepared.items.single().mimeType)
    }

    @Test
    fun `a closed gate is Locked`() = runTest {
        grants.result = VaultShareResult.Locked

        assertEquals(VaultSharePreparation.Locked, sharing.prepare(listOf(photo, vaultA)))
    }

    @Test
    fun `a failed grant is Failed, also when it throws`() = runTest {
        grants.result = VaultShareResult.Failed
        assertEquals(VaultSharePreparation.Failed, sharing.prepare(listOf(vaultA)))

        grants.result = null
        grants.failure = IllegalStateException("boom")
        assertEquals(VaultSharePreparation.Failed, sharing.prepare(listOf(vaultA)))
    }

    @Test
    fun `a grant that misses an item fails the share instead of leaving a vault uri in it`() =
        runTest {
            grants.result = VaultShareResult.Granted(emptyList())

            assertEquals(VaultSharePreparation.Failed, sharing.prepare(listOf(photo, vaultA)))
        }

    @Test
    fun `cancellation is not swallowed`() = runTest {
        grants.failure = kotlinx.coroutines.CancellationException("cancelled")

        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            kotlinx.coroutines.runBlocking { sharing.prepare(listOf(vaultA)) }
        }
    }

    @Test
    fun `a thumbnail uri is not an item and is never granted`() = runTest {
        val thumb = ShareItem("veil-vault://thumbs/-3", "image/jpeg")

        assertEquals(VaultSharePreparation.Ready(listOf(thumb)), sharing.prepare(listOf(thumb)))
        assertTrue(grants.calls.isEmpty())
    }

    @Test
    fun `the question is needed for vault ids until it is confirmed`() {
        assertFalse(sharing.needsConfirmation(listOf(1L, 2L)))
        assertTrue(sharing.needsConfirmation(listOf(1L, -2L)))
        assertTrue(sharing.needsConfirmation(listOf(-2L)))

        sharing.confirm()

        assertFalse(sharing.needsConfirmation(listOf(1L, -2L)))
    }
}
