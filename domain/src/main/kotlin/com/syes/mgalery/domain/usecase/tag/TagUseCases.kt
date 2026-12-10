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
import com.syes.mgalery.domain.repository.TagRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf

class ObserveTags @Inject constructor(private val repository: TagRepository) {
    operator fun invoke(scope: TagScope): Flow<List<Tag>> = repository.tags(scope)
}

class ObserveTagsWithCounts @Inject constructor(private val repository: TagRepository) {
    operator fun invoke(scope: TagScope): Flow<List<TagWithCount>> =
        repository.tagsWithCounts(scope)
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

class CreateTag @Inject constructor(private val repository: TagRepository) {
    suspend operator fun invoke(name: String, isPrivate: Boolean): TagEditResult {
        val existing = repository.tags(TagScope.ALL).first().map { it.name }
        return when (val check = TagNamePolicy.validate(name, existing)) {
            is TagNameCheck.Invalid -> TagEditResult.InvalidName(check.error)

            // Another create may have won since the check: the unique index refuses this one.
            is TagNameCheck.Valid ->
                repository.create(check.name, isPrivate)?.let { TagEditResult.Saved(it) }
                    ?: TagEditResult.InvalidName(TagNameError.DUPLICATE)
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

class DeleteTag @Inject constructor(private val repository: TagRepository) {
    /** False for the built-in tag (spec §3.3) or a tag that's already gone. */
    suspend operator fun invoke(tagId: Long): Boolean = repository.delete(tagId)
}

class AssignTags @Inject constructor(private val repository: TagRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>, tagIds: Collection<Long>) {
        if (mediaIds.isNotEmpty() && tagIds.isNotEmpty()) {
            repository.assign(mediaIds.toList(), tagIds.toList())
        }
    }
}

class RemoveTags @Inject constructor(private val repository: TagRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>, tagIds: Collection<Long>) {
        if (mediaIds.isNotEmpty() && tagIds.isNotEmpty()) {
            repository.remove(mediaIds.toList(), tagIds.toList())
        }
    }
}

class ObserveTagSearch @Inject constructor(private val repository: MediaRepository) {
    /** Visible pictures carrying every tag in [tagIds], newest first; nothing for no tags. */
    operator fun invoke(tagIds: Set<Long>): Flow<PagingData<MediaItem>> = if (tagIds.isEmpty()) {
        flowOf(PagingData.empty())
    } else {
        repository.pagedMedia(MediaFilter.Tagged(tagIds))
    }
}
