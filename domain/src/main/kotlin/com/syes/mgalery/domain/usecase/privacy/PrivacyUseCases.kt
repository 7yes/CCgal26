package com.syes.mgalery.domain.usecase.privacy

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.policy.VisibilityPolicy
import com.syes.mgalery.domain.repository.LockRepository
import com.syes.mgalery.domain.repository.RevealSelectionRepository
import com.syes.mgalery.domain.repository.TagRepository
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

class ObserveLockState @Inject constructor(private val lock: LockRepository) {
    operator fun invoke(): StateFlow<LockState> = lock.state
}

class UnlockVeil @Inject constructor(private val lock: LockRepository) {
    /** Only after a successful BiometricPrompt (spec §3.4). */
    operator fun invoke() = lock.set(LockState.UNLOCKED)
}

class LockVeil @Inject constructor(private val lock: LockRepository) {
    operator fun invoke() = lock.set(LockState.LOCKED)
}

class ObserveRevealSelection @Inject constructor(
    private val selection: RevealSelectionRepository,
    private val tags: TagRepository,
) {
    /**
     * The reveal selection, limited to private tags that exist: the selection is backed up but the
     * database isn't, and a deleted tag's ID must never reveal anything.
     */
    operator fun invoke(): Flow<Set<Long>> =
        combine(selection.selection, tags.tags(TagScope.PRIVATE)) { ids, private ->
            val existing = private.mapTo(HashSet()) { it.id }
            ids.filterTo(HashSet()) { it in existing }
        }.distinctUntilChanged()
}

class SetTagRevealed @Inject constructor(private val selection: RevealSelectionRepository) {
    suspend operator fun invoke(tagId: Long, revealed: Boolean) =
        selection.setRevealed(tagId, revealed)
}

/** Spec §3.4: the effective revealed set is the reveal selection while unlocked, else empty. */
class ObserveRevealedTags @Inject constructor(
    private val lock: LockRepository,
    private val observeRevealSelection: ObserveRevealSelection,
) {
    // Locked never reads the selection: nothing can be revealed, whatever DataStore holds.
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<Set<Long>> = lock.state
        .flatMapLatest { state ->
            if (state == LockState.UNLOCKED) observeRevealSelection() else flowOf(emptySet())
        }
        .distinctUntilChanged()

    suspend fun current(): Set<Long> = invoke().first()
}

class ObservePickerTags @Inject constructor(
    private val lock: LockRepository,
    private val tags: TagRepository,
) {
    /** Regular tags; private ones too while Veil is unlocked, so they can be given (spec §3.4). */
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<List<Tag>> = lock.state.flatMapLatest { state ->
        tags.tags(if (state == LockState.UNLOCKED) TagScope.ALL else TagScope.REGULAR)
    }
}

class ObserveSearchTags @Inject constructor(
    private val tags: TagRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Search chips (spec §3.3): regular tags, plus private ones only while revealed. */
    operator fun invoke(): Flow<List<Tag>> =
        combine(tags.tags(TagScope.ALL), revealedTags()) { all, revealed ->
            all.filter { !it.isPrivate || it.id in revealed }
        }
}

class ObserveVisibleMediaTags @Inject constructor(
    private val tags: TagRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** A picture's tags as Veil may show them: regular ones and revealed private ones. */
    operator fun invoke(mediaId: Long): Flow<List<Tag>> =
        combine(tags.tagsOf(mediaId, TagScope.ALL), revealedTags()) { list, revealed ->
            list.filter { !it.isPrivate || it.id in revealed }
        }
}

class ObserveMediaHidden @Inject constructor(
    private val tags: TagRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Whether Veil must hide the picture now ([VisibilityPolicy]). */
    operator fun invoke(mediaId: Long): Flow<Boolean> =
        combine(tags.tagsOf(mediaId, TagScope.PRIVATE), revealedTags()) { private, revealed ->
            !VisibilityPolicy.isVisible(private.mapTo(HashSet()) { it.id }, revealed)
        }.distinctUntilChanged()
}

class ObserveAnyMediaHidden @Inject constructor(
    private val tags: TagRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /**
     * Whether Veil must hide any of [mediaIds] now: every one is visible exactly when every private
     * tag any of them carries is revealed ([VisibilityPolicy]).
     */
    operator fun invoke(mediaIds: Collection<Long>): Flow<Boolean> {
        if (mediaIds.isEmpty()) return flowOf(false)
        return combine(
            tags.tagCounts(mediaIds.toList()),
            tags.tags(TagScope.PRIVATE),
            revealedTags(),
        ) { counts, private, revealed ->
            val carried = private.mapNotNullTo(HashSet()) { tag -> tag.id.takeIf { it in counts } }
            !VisibilityPolicy.isVisible(carried, revealed)
        }.distinctUntilChanged()
    }
}

class GetLockCount @Inject constructor(private val lock: LockRepository) {
    /** See [LockRepository.lockCount]. */
    operator fun invoke(): Long = lock.lockCount.value
}
