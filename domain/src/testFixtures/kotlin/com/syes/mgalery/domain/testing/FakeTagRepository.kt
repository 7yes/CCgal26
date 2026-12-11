package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.policy.TagNamePolicy
import com.syes.mgalery.domain.repository.TagRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * In-memory tags. Starts with the built-in "Private" tag, like a fresh database. Counts every
 * assignment (no visibility rule: that's the DAO's job, tested in `:data`).
 *
 * Unlike Room, it:
 * - keeps assignments to unknown media or tag IDs (Room skips pictures and tags that left the
 *   index);
 * - sorts by name with [String.CASE_INSENSITIVE_ORDER], which folds every letter (SQLite's NOCASE
 *   folds ASCII only), so names with non-ASCII letters can come in another order on the device.
 */
class FakeTagRepository : TagRepository {
    val tagsState = MutableStateFlow(listOf(PRIVATE_TAG))

    /** (mediaId, tagId) pairs. */
    val assignments = MutableStateFlow<Set<Pair<Long, Long>>>(emptySet())

    /** Runs at the start of [create]: suspend it to hold a create in flight, or add a rival. */
    var onCreate: suspend () -> Unit = {}

    /** Runs at the start of [rename]. */
    var onRename: suspend () -> Unit = {}

    private var nextId = PRIVATE_TAG.id + 1

    /** Adds a tag directly (test setup). */
    fun add(name: String, isPrivate: Boolean = false): Tag {
        val tag = Tag(nextId++, name, isPrivate, isBuiltIn = false)
        tagsState.update { it + tag }
        return tag
    }

    override fun tags(scope: TagScope): Flow<List<Tag>> = tagsState.map { it.inScope(scope) }

    override fun tagsWithCounts(scope: TagScope, revealed: Set<Long>): Flow<List<TagWithCount>> =
        combine(tagsState, assignments) { tags, pairs ->
            tags.inScope(scope).map { tag ->
                TagWithCount(tag, pairs.count { it.second == tag.id })
            }
        }

    override fun privateTagsWithCounts(): Flow<List<TagWithCount>> =
        tagsWithCounts(TagScope.PRIVATE, emptySet())

    override fun tagsOf(mediaId: Long, scope: TagScope): Flow<List<Tag>> =
        combine(tagsState, assignments) { tags, pairs ->
            tags.inScope(scope).filter { (mediaId to it.id) in pairs }
        }

    override fun tagCounts(mediaIds: List<Long>): Flow<Map<Long, Int>> = assignments.map { pairs ->
        pairs.filter { it.first in mediaIds }.groupingBy { it.second }.eachCount()
    }

    override suspend fun create(name: String, isPrivate: Boolean): Tag? {
        onCreate()
        if (tagsState.value.any { it.name.equals(name, ignoreCase = true) }) return null
        return add(name, isPrivate)
    }

    override suspend fun rename(tagId: Long, name: String): Boolean {
        onRename()
        val tag = tagsState.value.find { it.id == tagId } ?: return false
        if (tag.isBuiltIn) return false
        val taken = tagsState.value.any {
            it.id != tagId && it.name.equals(name, ignoreCase = true)
        }
        if (taken) return false
        tagsState.update { list -> list.map { if (it.id == tagId) it.copy(name = name) else it } }
        return true
    }

    override suspend fun delete(tagId: Long): Boolean {
        val tag = tagsState.value.find { it.id == tagId } ?: return false
        if (tag.isBuiltIn) return false
        tagsState.update { list -> list.filterNot { it.id == tagId } }
        assignments.update { pairs -> pairs.filterNot { it.second == tagId }.toSet() }
        return true
    }

    override suspend fun assign(mediaIds: List<Long>, tagIds: List<Long>) {
        assignments.update { pairs ->
            pairs + mediaIds.flatMap { mediaId -> tagIds.map { mediaId to it } }
        }
    }

    override suspend fun remove(mediaIds: List<Long>, tagIds: List<Long>) {
        assignments.update { pairs ->
            pairs.filterNot { it.first in mediaIds && it.second in tagIds }.toSet()
        }
    }

    private fun List<Tag>.inScope(scope: TagScope): List<Tag> = filter {
        when (scope) {
            TagScope.REGULAR -> !it.isPrivate
            TagScope.PRIVATE -> it.isPrivate
            TagScope.ALL -> true
        }
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    companion object {
        val PRIVATE_TAG = Tag(
            id = Tag.PRIVATE_ID,
            name = TagNamePolicy.BUILT_IN_PRIVATE_NAME,
            isPrivate = true,
            isBuiltIn = true,
        )
    }
}
