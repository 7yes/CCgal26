package com.syes.mgalery.core.privacy

import com.syes.mgalery.domain.model.MediaItem

/**
 * Whether the item must never be drawn while Veil is locked (see [LocalHidePrivate]): it carries a
 * private tag, or it lives in the encrypted vault (private by definition, even while its last
 * private tag is being removed).
 */
val MediaItem.isPrivate: Boolean
    get() = hasPrivateTags || isVault

/** Vault items have negative ids (MediaStore ids are positive): for paths that only carry an id. */
fun isVaultId(mediaId: Long): Boolean = mediaId < 0
