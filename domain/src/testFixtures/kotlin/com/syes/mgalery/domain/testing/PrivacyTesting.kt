package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.repository.LockRepository
import com.syes.mgalery.domain.repository.RevealSelectionRepository
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealSelection
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags

/** The effective revealed set over fakes; locked and empty by default. */
fun revealedTags(
    lock: LockRepository = FakeLockRepository(),
    selection: RevealSelectionRepository = FakeRevealSelectionRepository(),
    tags: TagRepository = FakeTagRepository(),
) = ObserveRevealedTags(lock, ObserveRevealSelection(selection, tags))
