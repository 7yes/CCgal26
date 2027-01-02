package com.syes.mgalery.domain.usecase.tag

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.policy.TagNameCheck
import com.syes.mgalery.domain.policy.TagNamePolicy
import com.syes.mgalery.domain.repository.MediaRepository
import com.syes.mgalery.domain.repository.RevealSelectionRepository
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

class ObserveTags @Inject constructor(private val repository: TagRepository) {
    operator fun invoke(scope: TagScope): Flow<List<Tag>> = repository.tags(scope)
}

class ObserveTagsWithCounts @Inject constructor(
    private val repository: TagRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Counts only pictures Veil shows right now (spec §3.4). */
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(scope: TagScope): Flow<List<TagWithCount>> =
        revealedTags().flatMapLatest { repository.tagsWithCounts(scope, it) }
}

class ObservePrivateTagsWithCounts @Inject constructor(private val repository: TagRepository) {
    /** Veil Keys: private tags with inclusive counts. */
    operator fun invoke(): Flow<List<TagWithCount>> = repository.privateTagsWithCounts()
}

class ObserveMediaTags @Inject constructor(private val repository: TagRepository) {
    operator fun invoke(mediaId: Long, scope: TagScope): Flow<List<Tag>> =
        repository.tagsOf(mediaId, scope)
}

class ObserveTagCounts @Inject constructor(private val repository: TagRepository) {
    /** For each tag, how many of [mediaIds] carry it (the picker's all / some / none). */
    operator fun invoke(mediaIds: Collection<Long>): Flow<Map<Long, Int>> =
        if (mediaIds.isEmpty()) flowOf(emptyMap()) else repository.tagCounts(mediaIds.toList())
}

class CreateTag @Inject constructor(
    private val repository: TagRepository,
    private val selection: RevealSelectionRepository,
) {
    /**
     * A new private tag always starts hidden: the reveal selection is backed up but the database
     * isn't, so a restored selection may hold the ID the new tag gets.
     */
    suspend operator fun invoke(name: String, isPrivate: Boolean): TagEditResult {
        val existing = repository.tags(TagScope.ALL).first().map { it.name }
        return when (val check = TagNamePolicy.validate(name, existing)) {
            is TagNameCheck.Invalid -> TagEditResult.InvalidName(check.error)

            // Another create may have won since the check: the unique index refuses this one.
            is TagNameCheck.Valid -> {
                val tag = repository.create(check.name, isPrivate)
                if (tag != null && tag.isPrivate) selection.setRevealed(tag.id, revealed = false)
                tag?.let { TagEditResult.Saved(it) }
                    ?: TagEditResult.InvalidName(TagNameError.DUPLICATE)
            }
        }
    }
}

class RenameTag @Inject constructor(private val repository: TagRepository) {
    /** A case-only change of the same tag is allowed; the built-in tag never changes. */
    suspend operator fun invoke(tagId: Long, name: String): TagEditResult {
        val all = repository.tags(TagScope.ALL).first()
        val tag = all.find { it.id == tagId }
        if (tag == null || tag.isBuiltIn) return TagEditResult.NotAllowed
        val others = all.filter { it.id != tagId }.map { it.name }
        return when (val check = TagNamePolicy.validate(name, others)) {
            is TagNameCheck.Invalid -> TagEditResult.InvalidName(check.error)

            is TagNameCheck.Valid -> when {
                repository.rename(tagId, check.name) ->
                    TagEditResult.Saved(tag.copy(name = check.name))

                // Refused, and the tag is gone: it was deleted since the check.
                !exists(tagId) -> TagEditResult.NotAllowed

                // Another rename or create took the name since the check.
                else -> TagEditResult.InvalidName(TagNameError.DUPLICATE)
            }
        }
    }

    private suspend fun exists(tagId: Long): Boolean =
        repository.tags(TagScope.ALL).first().any { it.id == tagId }
}

class DeleteTag @Inject constructor(
    private val repository: TagRepository,
    private val selection: RevealSelectionRepository,
    private val vault: VaultCoordinator,
) {
    /**
     * False for the built-in tag (spec §3.3) or a tag that's already gone. A deleted tag leaves the
     * reveal selection too (spec §3.5), and the vault items that lost their last private tag with
     * it come back out of the vault. The confirmation's count is
     * `VaultCoordinator.restoredByDeleting`, asked before.
     */
    suspend operator fun invoke(tagId: Long): Boolean = withContext(NonCancellable) {
        // Not cancellable: closing the screen right after the write must not leave vault items
        // without a private tag unrestored.
        val deleted = repository.delete(tagId)
        if (deleted) {
            try {
                selection.setRevealed(tagId, revealed = false)
            } finally {
                // A failing selection store must not skip the restore.
                vault.reconcile()
            }
        }
        deleted
    }
}

class AssignTags @Inject constructor(
    private val repository: TagRepository,
    private val vault: VaultCoordinator,
) {
    /**
     * A private tag moves the pictures that had none into the vault (decided before the write: it
     * depends on what they carry now).
     */
    suspend operator fun invoke(mediaIds: Collection<Long>, tagIds: Collection<Long>) {
        if (mediaIds.isEmpty() || tagIds.isEmpty()) return
        // Not cancellable: the write and its vault trigger go together (a private picture whose
        // move-in was dropped would stay readable by other apps).
        withContext(NonCancellable) {
            val toSecure = vault.candidatesToSecure(mediaIds, tagIds)
            repository.assign(mediaIds.toList(), tagIds.toList())
            vault.secure(toSecure)
        }
    }
}

class RemoveTags @Inject constructor(
    private val repository: TagRepository,
    private val vault: VaultCoordinator,
) {
    /** Vault items left without a private tag come back out of the vault. */
    suspend operator fun invoke(mediaIds: Collection<Long>, tagIds: Collection<Long>) {
        if (mediaIds.isEmpty() || tagIds.isEmpty()) return
        withContext(NonCancellable) {
            repository.remove(mediaIds.toList(), tagIds.toList())
            vault.reconcile()
        }
    }
}

class ObserveTagSearch @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Visible pictures carrying every tag in [tagIds], newest first; nothing for no tags. */
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(tagIds: Set<Long>): Flow<PagingData<MediaItem>> = if (tagIds.isEmpty()) {
        flowOf(PagingData.empty())
    } else {
        revealedTags().flatMapLatest { repository.pagedMedia(MediaFilter.Tagged(tagIds), it) }
    }
}
