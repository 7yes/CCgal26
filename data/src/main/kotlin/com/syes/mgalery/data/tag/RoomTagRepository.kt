package com.syes.mgalery.data.tag

import android.database.sqlite.SQLiteConstraintException
import com.syes.mgalery.data.db.TagDao
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.repository.TagRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Singleton
class RoomTagRepository @Inject constructor(private val dao: TagDao) : TagRepository {

    override fun tags(scope: TagScope): Flow<List<Tag>> =
        dao.tags(scope.includesRegular, scope.includesPrivate)
            .map { rows -> rows.map { it.toDomain() } }
            .distinctUntilChanged()

    override fun tagsWithCounts(scope: TagScope, revealed: Set<Long>): Flow<List<TagWithCount>> =
        dao.tagsWithCounts(scope.includesRegular, scope.includesPrivate, revealed.toList())
            .map { rows -> rows.map { TagWithCount(it.tag.toDomain(), it.count) } }
            .distinctUntilChanged()

    override fun privateTagsWithCounts(): Flow<List<TagWithCount>> = dao.privateTagsWithCounts()
        .map { rows -> rows.map { TagWithCount(it.tag.toDomain(), it.count) } }
        .distinctUntilChanged()

    override fun tagsOf(mediaId: Long, scope: TagScope): Flow<List<Tag>> =
        dao.tagsOf(mediaId, scope.includesRegular, scope.includesPrivate)
            .map { rows -> rows.map { it.toDomain() } }
            .distinctUntilChanged()

    override fun tagCounts(mediaIds: List<Long>): Flow<Map<Long, Int>> = dao.counts(mediaIds)
        .map { rows -> rows.associate { it.tagId to it.count } }
        .distinctUntilChanged()

    override suspend fun create(name: String, isPrivate: Boolean): Tag? = try {
        val id = dao.insert(TagEntity(name = name, isPrivate = isPrivate))
        Tag(id = id, name = name, isPrivate = isPrivate, isBuiltIn = false)
    } catch (e: SQLiteConstraintException) {
        // The unique NOCASE index: another tag took the name since it was validated.
        null
    }

    override suspend fun rename(tagId: Long, name: String): Boolean = try {
        dao.rename(tagId, name) == 1
    } catch (e: SQLiteConstraintException) {
        false
    }

    override suspend fun delete(tagId: Long): Boolean = dao.delete(tagId) == 1

    // Selections stay far below SQLite's 32,766-parameter limit (API 35+), as in toggleFavorites.
    override suspend fun assign(mediaIds: List<Long>, tagIds: List<Long>) {
        if (mediaIds.isNotEmpty() && tagIds.isNotEmpty()) dao.assign(mediaIds, tagIds)
    }

    override suspend fun remove(mediaIds: List<Long>, tagIds: List<Long>) {
        if (mediaIds.isNotEmpty() && tagIds.isNotEmpty()) dao.remove(mediaIds, tagIds)
    }

    private val TagScope.includesRegular: Boolean get() = this != TagScope.PRIVATE

    private val TagScope.includesPrivate: Boolean get() = this != TagScope.REGULAR
}

internal fun TagEntity.toDomain() =
    Tag(id = id, name = name, isPrivate = isPrivate, isBuiltIn = isBuiltIn)
