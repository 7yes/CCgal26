package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import kotlinx.coroutines.flow.Flow

interface TagRepository {
    /** Tags in [scope], by name (ignoring case). */
    fun tags(scope: TagScope): Flow<List<Tag>>

    /** Tags in [scope] with how many pictures visible with [revealed] carry each, by name. */
    fun tagsWithCounts(scope: TagScope, revealed: Set<Long> = emptySet()): Flow<List<TagWithCount>>

    /** Private tags with inclusive counts (Veil Keys): every shown picture carrying each. */
    fun privateTagsWithCounts(): Flow<List<TagWithCount>>

    /** The tags in [scope] on one picture, by name. */
    fun tagsOf(mediaId: Long, scope: TagScope): Flow<List<Tag>>

    /** For each tag, how many of [mediaIds] carry it; tags on none of them are absent. */
    fun tagCounts(mediaIds: List<Long>): Flow<Map<Long, Int>>

    /** Inserts a tag whose name is already validated; null when the name is taken (a race). */
    suspend fun create(name: String, isPrivate: Boolean): Tag?

    /** Renames a non-built-in tag; false when it's built in, gone, or the name is taken. */
    suspend fun rename(tagId: Long, name: String): Boolean

    /** Deletes a non-built-in tag and its assignments; false when it's built in or gone. */
    suspend fun delete(tagId: Long): Boolean

    /** Gives every tag in [tagIds] to every still-indexed picture in [mediaIds] (atomic). */
    suspend fun assign(mediaIds: List<Long>, tagIds: List<Long>)

    /** Removes every tag in [tagIds] from every picture in [mediaIds] (atomic). */
    suspend fun remove(mediaIds: List<Long>, tagIds: List<Long>)
}
