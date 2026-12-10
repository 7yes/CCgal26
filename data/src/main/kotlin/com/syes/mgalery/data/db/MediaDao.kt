package com.syes.mgalery.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// Single visibility fragment for every gallery query (M4 adds the private-tag rule here).
private const val VISIBLE = "m.isTrashed = 0 AND m.isAvailable = 1"
private const val FROM_WITH_FAVORITES = "FROM media m LEFT JOIN favorites f ON f.mediaId = m.id"

// One query serves All (null, 0), Favorites (null, 1) and a folder (bucketId, 0).
private const val FILTER =
    "(:bucketId IS NULL OR m.bucketId = :bucketId) " +
        "AND (:favoritesOnly = 0 OR f.mediaId IS NOT NULL)"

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
