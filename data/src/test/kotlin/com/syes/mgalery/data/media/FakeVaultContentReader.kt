package com.syes.mgalery.data.media

import com.syes.mgalery.data.vault.VaultContentReader
import com.syes.mgalery.domain.model.MediaDetails
import java.nio.channels.SeekableByteChannel

/** Only `details` is scriptable; the repository never needs the other reads. */
class FakeVaultContentReader : VaultContentReader {
    var detailsResult: MediaDetails? = null
    var detailsFailure: Exception? = null
    val detailsCalls = mutableListOf<Long>()

    override suspend fun thumbnail(vaultId: Long): ByteArray? = error("not used")

    override suspend fun openItem(vaultId: Long): SeekableByteChannel = error("not used")

    override suspend fun details(vaultId: Long): MediaDetails? {
        detailsCalls += vaultId
        detailsFailure?.let { throw it }
        return detailsResult
    }
}
