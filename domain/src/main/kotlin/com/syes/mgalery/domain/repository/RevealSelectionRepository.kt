package com.syes.mgalery.domain.repository

import kotlinx.coroutines.flow.Flow

/**
 * The private tag IDs Veil may reveal once unlocked (spec §3.4, §5.3); edited only in Veil Keys.
 */
interface RevealSelectionRepository {
    /** Empty until the user turns a tag on. May hold IDs of tags that no longer exist. */
    val selection: Flow<Set<Long>>

    suspend fun setRevealed(tagId: Long, revealed: Boolean)
}
