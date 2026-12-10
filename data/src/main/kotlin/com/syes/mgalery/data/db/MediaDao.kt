package com.syes.mgalery.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

private const val FROM_WITH_FAVORITES = "FROM media m LEFT JOIN favorites f ON f.mediaId = m.id"

// One query serves All (null, 0), Favorites (null, 1) and a folder (bucketId, 0).
private const val FILTER =
    "(:bucketId IS NULL OR m.bucketId = :bucketId) " +
        "AND (:favoritesOnly = 0 OR f.mediaId IS NOT NULL)"

// AND search (spec §5.2): pictures carrying every one of the :tagCount distinct IDs in :tagIds.
private const val HAS_ALL_TAGS =
    "m.id IN (SELECT mediaId FROM media_tags WHERE tagId IN (:tagIds) " +
        "GROUP BY mediaId HAVING COUNT(DISTINCT tagId) = :tagCount)"

@Dao
interface MediaDao {

    @Query(
        "SELECT m.*, (f.mediaId IS NOT NULL) AS isFavorite $FROM_WITH_FAVORITES " +
            "WHERE $VISIBLE AND $FILTER ORDER BY m.sortKey DESC, m.id DESC",
    )
    fun paged(bucketId: Long?, favoritesOnly: Boolean): PagingSource<Int, MediaWithFavorite>

    /** Number of visible items ordered before (sortKey, id) — the item's index in [paged]. */
    @Query(
        "SELECT COUNT(*) $FROM_WITH_FAVORITES WHERE $VISIBLE AND $FILTER " +
            "AND (m.sortKey > :sortKey OR (m.sortKey = :sortKey AND m.id > :id))",
    )
    suspend fun countBefore(bucketId: Long?, favoritesOnly: Boolean, sortKey: Long, id: Long): Int

    /** Tag search, newest first: the same order as every grid. */
    @Query(
        "SELECT m.*, (f.mediaId IS NOT NULL) AS isFavorite $FROM_WITH_FAVORITES " +
            "WHERE $VISIBLE AND $HAS_ALL_TAGS ORDER BY m.sortKey DESC, m.id DESC",
    )
    fun pagedTagged(tagIds: List<Long>, tagCount: Int): PagingSource<Int, MediaWithFavorite>

    /** Number of matches ordered before (sortKey, id) — the item's index in [pagedTagged]. */
    @Query(
        "SELECT COUNT(*) FROM media m WHERE $VISIBLE AND $HAS_ALL_TAGS " +
            "AND (m.sortKey > :sortKey OR (m.sortKey = :sortKey AND m.id > :id))",
    )
    suspend fun countBeforeTagged(tagIds: List<Long>, tagCount: Int, sortKey: Long, id: Long): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM media m WHERE m.id = :mediaId AND $VISIBLE " +
            "AND $HAS_ALL_TAGS)",
    )
    suspend fun matchesTags(mediaId: Long, tagIds: List<Long>, tagCount: Int): Boolean

    @Query("SELECT * FROM media WHERE id = :id")
    suspend fun get(id: Long): MediaEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE mediaId = :mediaId)")
    suspend fun isFavorite(mediaId: Long): Boolean

    // SQLite returns the bare columns (bucketName, uri) from the row holding MAX(sortKey):
    // the cover is the newest photo.
    @Query(
        "SELECT m.bucketId AS bucketId, m.bucketName AS bucketName, m.uri AS coverUri, " +
            "COUNT(*) AS count, MAX(m.sortKey) AS latest FROM media m WHERE $VISIBLE " +
            "GROUP BY m.bucketId ORDER BY latest DESC",
    )
    fun folders(): Flow<List<FolderRow>>

    @Query(
        "SELECT COUNT(*) AS count, m.uri AS coverUri, MAX(m.sortKey) AS latest " +
            "$FROM_WITH_FAVORITES " +
            "WHERE $VISIBLE AND (:favoritesOnly = 0 OR f.mediaId IS NOT NULL)",
    )
    fun collection(favoritesOnly: Boolean): Flow<CollectionRow>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addFavorite(favorite: FavoriteEntity)

    @Query("SELECT COUNT(*) FROM media WHERE id IN (:ids)")
    suspend fun countExisting(ids: List<Long>): Int

    @Query("SELECT COUNT(*) FROM favorites WHERE mediaId IN (:ids)")
    suspend fun countFavorites(ids: List<Long>): Int

    // INSERT … SELECT: IDs that left the index are skipped (OR IGNORE doesn't cover FK failures).
    @Query(
        "INSERT OR IGNORE INTO favorites (mediaId, addedAt) " +
            "SELECT id, :now FROM media WHERE id IN (:ids)",
    )
    suspend fun addFavorites(ids: List<Long>, now: Long)

    @Query("DELETE FROM favorites WHERE mediaId IN (:ids)")
    suspend fun removeFavorites(ids: List<Long>)

    /**
     * Favorites every existing picture in [ids], or removes them all when every one already is.
     * Selections stay far below SQLite's 32,766-parameter limit (API 35+), so no chunking.
     */
    @Transaction
    suspend fun toggleFavorites(ids: List<Long>, now: Long) {
        if (countFavorites(ids) < countExisting(ids)) {
            addFavorites(ids, now)
        } else {
            removeFavorites(ids)
        }
    }

    @Query(
        "SELECT m.uri FROM media m WHERE m.id IN (:ids) AND $VISIBLE " +
            "ORDER BY m.sortKey DESC, m.id DESC",
    )
    suspend fun visibleUris(ids: List<Long>): List<String>

    // --- Sync. Upsert (INSERT … ON CONFLICT UPDATE), never REPLACE:
    // REPLACE deletes first and would cascade favorites.

    @Upsert
    suspend fun upsert(rows: List<MediaEntity>)

    @Query("SELECT id, volumeName, fingerprint FROM media WHERE id IN (:ids)")
    suspend fun identities(ids: List<Long>): List<MediaIdentity>

    /**
     * Writes MediaStore rows. A row whose ID is indexed for another volume, or (with [verify])
     * with another fingerprint, is another picture reusing the ID: the old row is deleted first,
     * so its favorite, trash-log entry and tags cascade instead of moving to the new picture.
     * [rows] stay within one sync batch (≤ 500), far below SQLite's parameter limit.
     */
    @Transaction
    suspend fun store(rows: List<MediaEntity>, verify: Boolean) {
        if (rows.isEmpty()) return
        val known = identities(rows.map { it.id }).associateBy { it.id }
        val reused = rows.filter { row ->
            val old = known[row.id] ?: return@filter false
            old.volumeName != row.volumeName || (verify && old.fingerprint != row.fingerprint)
        }
        if (reused.isNotEmpty()) delete(reused.map { it.id })
        upsert(rows)
    }

    @Query("SELECT id FROM media WHERE volumeName = :volume")
    suspend fun idsIn(volume: String): List<Long>

    @Query("SELECT id, volumeName FROM media WHERE id IN (:ids)")
    suspend fun volumesOf(ids: List<Long>): List<MediaVolume>

    @Query("DELETE FROM media WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)

    @Query(
        "UPDATE media SET isAvailable = :available " +
            "WHERE id IN (:ids) AND isAvailable != :available",
    )
    suspend fun setAvailable(ids: List<Long>, available: Boolean)

    @Query("UPDATE media SET isAvailable = 1 WHERE volumeName = :volume AND isAvailable = 0")
    suspend fun markVolumeAvailable(volume: String)

    @Query(
        "UPDATE media SET isAvailable = 0 WHERE volumeName NOT IN (:mounted) AND isAvailable = 1",
    )
    suspend fun markOtherVolumesUnavailable(mounted: List<String>)
}
