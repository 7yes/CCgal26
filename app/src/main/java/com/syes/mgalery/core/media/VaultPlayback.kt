package com.syes.mgalery.core.media

import androidx.compose.runtime.staticCompositionLocalOf
import com.syes.mgalery.core.vault.VaultAccess
import com.syes.mgalery.data.vault.VaultContentReader
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/**
 * What the video player needs to play vault videos: the gate-enforcing [reader] and the gate's
 * state ([isOpen]), so the player can be released the moment the gate closes.
 */
class VaultPlayback(val reader: VaultContentReader, val isOpen: StateFlow<Boolean>) {
    @Inject
    constructor(reader: VaultContentReader, access: VaultAccess) : this(reader, access.isOpenFlow)
}

/** Provided by the activities; null (previews, tests) means vault videos cannot play. */
val LocalVaultPlayback = staticCompositionLocalOf<VaultPlayback?> { null }
