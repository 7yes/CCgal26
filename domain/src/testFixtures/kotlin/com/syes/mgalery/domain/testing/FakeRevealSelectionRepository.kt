package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.repository.RevealSelectionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class FakeRevealSelectionRepository : RevealSelectionRepository {
    val state = MutableStateFlow<Set<Long>>(emptySet())
    override val selection: Flow<Set<Long>> = state

    override suspend fun setRevealed(tagId: Long, revealed: Boolean) =
        state.update { if (revealed) it + tagId else it - tagId }
}
