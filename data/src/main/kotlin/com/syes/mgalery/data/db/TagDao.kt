package com.syes.mgalery.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

// Which tags a scope lists (TagScope.REGULAR / PRIVATE / ALL).
private const val IN_SCOPE =
    "((:includeRegular = 1 AND t.isPrivate = 0) OR (:includePrivate = 1 AND t.isPrivate = 1))"
private const val BY_NAME = "ORDER BY t.name COLLATE NOCASE, t.id"

@Dao
interface TagDao {

    @Query("SELECT t.* FROM tags t WHERE $IN_SCOPE $BY_NAME")
    fun tags(includeRegular: Boolean, includePrivate: Boolean): Flow<List<TagEntity>>

    /** Counts only pictures the gallery shows: hidden pictures stay out of counts (spec §3.4). */
    @Query(
        "SELECT t.*, (SELECT COUNT(*) FROM media_tags mt JOIN media m ON m.id = mt.mediaId " +
            "WHERE mt.tagId = t.id AND $VISIBLE) AS count FROM tags t WHERE $IN_SCOPE $BY_NAME",
    )
    fun tagsWithCounts(
        includeRegular: Boolean,
        includePrivate: Boolean,
        revealedIds: List<Long>,
    ): Flow<List<TagCountRow>>

    /** Veil Keys' private tags with inclusive counts: every shown picture carrying each. */
    @Query(
        "SELECT t.*, (SELECT COUNT(*) FROM media_tags mt JOIN media m ON m.id = mt.mediaId " +
            "WHERE mt.tagId = t.id AND $SHOWN) AS count FROM tags t WHERE t.isPrivate = 1 $BY_NAME",
    )
    fun privateTagsWithCounts(): Flow<List<TagCountRow>>

    @Query(
        "SELECT t.* FROM tags t JOIN media_tags mt ON mt.tagId = t.id " +
            "WHERE mt.mediaId = :mediaId AND $IN_SCOPE $BY_NAME",
    )
    fun tagsOf(
        mediaId: Long,
        includeRegular: Boolean,
        includePrivate: Boolean,
    ): Flow<List<TagEntity>>

    /** For each tag, how many of [mediaIds] carry it; tags on none of them are absent. */
    @Query(
        "SELECT tagId, COUNT(*) AS count FROM media_tags WHERE mediaId IN (:mediaIds) " +
            "GROUP BY tagId",
    )
    fun counts(mediaIds: List<Long>): Flow<List<TagUsageRow>>

    /** Throws `SQLiteConstraintException` when the name is taken (ignoring case). */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(tag: TagEntity): Long

    /** Rows changed: 0 for the built-in tag or a gone one. Throws when the name is taken. */
    @Query("UPDATE tags SET name = :name WHERE id = :tagId AND isBuiltIn = 0")
    suspend fun rename(tagId: Long, name: String): Int

    /** Deletes a tag and its assignments (cascade); 0 for the built-in tag or a gone one. */
    @Query("DELETE FROM tags WHERE id = :tagId AND isBuiltIn = 0")
    suspend fun delete(tagId: Long): Int

    // INSERT … SELECT: pictures and tags that left the index are skipped (OR IGNORE doesn't cover
    // FK failures), repeats are ignored.
    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT m.id, t.id " +
            "FROM media m, tags t WHERE m.id IN (:mediaIds) AND t.id IN (:tagIds)",
    )
    suspend fun assign(mediaIds: List<Long>, tagIds: List<Long>)

    /**
     * Removes [tagIds] from [mediaIds]. A private tag removed by hand is also forgotten where the
     * sync carried it for those pictures' fingerprints, so a later ID change doesn't undo a
     * deliberate un-hide.
     */
    @Transaction
    suspend fun remove(mediaIds: List<Long>, tagIds: List<Long>) {
        forgetCarriedPrivateTags(mediaIds, tagIds)
        removeAssignments(mediaIds, tagIds)
    }

    @Query("DELETE FROM media_tags WHERE mediaId IN (:mediaIds) AND tagId IN (:tagIds)")
    suspend fun removeAssignments(mediaIds: List<Long>, tagIds: List<Long>)

    @Query(
        "DELETE FROM carried_tags WHERE tagId IN (:tagIds) " +
            "AND tagId IN (SELECT id FROM tags WHERE isPrivate = 1) " +
            "AND fingerprint IN (SELECT fingerprint FROM media WHERE id IN (:mediaIds))",
    )
    suspend fun forgetCarriedPrivateTags(mediaIds: List<Long>, tagIds: List<Long>)
}
