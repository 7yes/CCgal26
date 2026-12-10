package com.syes.mgalery.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

// What the Recycle bin shows: trashed pictures Veil can read now (M4 adds the private-tag rule here).
private const val IN_BIN = "m.isTrashed = 1 AND m.isAvailable = 1"

@Dao
interface TrashDao {

    // MediaStore sets DATE_EXPIRES to trash time + 30 days for every trashed item, whoever trashed
    // it: ordering by it shows the most recently trashed first.
    @Query(
        "SELECT m.*, (f.mediaId IS NOT NULL) AS isFavorite " +
            "FROM media m LEFT JOIN favorites f ON f.mediaId = m.id " +
            "WHERE $IN_BIN ORDER BY m.dateExpires DESC, m.id DESC",
    )
    fun paged(): PagingSource<Int, MediaWithFavorite>

    @Query("SELECT COUNT(*) FROM media m WHERE $IN_BIN")
    fun count(): Flow<Int>

    /** Pictures among [ids] that are in the timeline (can be moved to the bin). */
    @Query("SELECT id, uri FROM media WHERE id IN (:ids) AND isTrashed = 0 AND isAvailable = 1")
    suspend fun trashable(ids: List<Long>): List<MediaUri>

    @Query("SELECT m.id, m.uri FROM media m WHERE m.id IN (:ids) AND $IN_BIN")
    suspend fun inBin(ids: List<Long>): List<MediaUri>

    @Query("SELECT m.id, m.uri FROM media m WHERE $IN_BIN")
    suspend fun allInBin(): List<MediaUri>

    /** Auto-empty candidates: in the bin and still in the trash Veil put them in (same expiry). */
    @Query(
        "SELECT m.id, m.uri FROM media m JOIN trash_log t ON t.mediaId = m.id " +
            "WHERE $IN_BIN AND m.dateExpires IS t.dateExpires",
    )
    suspend fun trashedByVeil(): List<MediaUri>

    @Query("SELECT mediaId FROM trash_log ORDER BY mediaId")
    suspend fun loggedIds(): List<Long>

    /**
     * Logs pictures Veil trashed, keeping only those MediaStore reports as trashed, with the
     * expiry MediaStore gave them. Replaces an older entry (Veil trashed the picture again).
     */
    @Query(
        "INSERT OR REPLACE INTO trash_log (mediaId, trashedAt, dateExpires) " +
            "SELECT id, :now, dateExpires FROM media WHERE id IN (:ids) AND isTrashed = 1",
    )
    suspend fun log(ids: List<Long>, now: Long)

    /**
     * Forgets pictures that left the bin (restored here or elsewhere) or were trashed again by
     * another app (another expiry); deleted ones cascade.
     */
    @Query(
        "DELETE FROM trash_log WHERE mediaId IN (SELECT m.id FROM media m " +
            "JOIN trash_log t ON t.mediaId = m.id " +
            "WHERE m.isTrashed = 0 OR m.dateExpires IS NOT t.dateExpires)",
    )
    suspend fun pruneStale()

    /** A new MediaStore version may reuse IDs: drop the volume's entries so none points at another picture. */
    @Query(
        "DELETE FROM trash_log WHERE mediaId IN (SELECT id FROM media WHERE volumeName = :volume)",
    )
    suspend fun forgetVolume(volume: String)
}
