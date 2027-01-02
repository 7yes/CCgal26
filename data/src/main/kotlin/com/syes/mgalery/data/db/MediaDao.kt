package com.syes.mgalery.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

private const val FROM_WITH_FAVORITES = "FROM media m LEFT JOIN favorites f ON f.mediaId = m.id"

// A grid row: the picture, its favorite flag and whether it carries a private tag.
private const val ROW_COLUMNS =
    "m.*, (f.mediaId IS NOT NULL) AS isFavorite, $HAS_PRIVATE_TAGS AS hasPrivateTags"

private const val NEWEST_FIRST = "ORDER BY m.sortKey DESC, m.id DESC"

// Ordered before (sortKey, id) in NEWEST_FIRST: counting these gives an item's index.
private const val BEFORE = "(m.sortKey > :sortKey OR (m.sortKey = :sortKey AND m.id > :id))"

// One query serves All (null, 0), Favorites (null, 1) and a folder (bucketId, 0).
private const val FILTER =
    "(:bucketId IS NULL OR m.bucketId = :bucketId) " +
        "AND (:favoritesOnly = 0 OR f.mediaId IS NOT NULL)"

// Every grid query narrows by type: `:mediaType` null keeps pictures and videos (see toColumn).
private const val TYPE_MATCH = "(:mediaType IS NULL OR m.mediaType = :mediaType)"

// AND search (spec §5.2): pictures carrying every one of the :tagCount distinct IDs in :tagIds.
private const val HAS_ALL_TAGS =
    "m.id IN (SELECT mediaId FROM media_tags WHERE tagId IN (:tagIds) " +
        "GROUP BY mediaId HAVING COUNT(DISTINCT tagId) = :tagCount)"

// Vault rows are not in MediaStore: the sync's and the tag logic's queries never match them,
// as donors (`d`, `m`) or recipients (`n`).
//
// An original whose encrypted copy is committed (vault_item ENCRYPTED) is no tag donor either: the
// vault row already holds its tags, and carrying or sharing them by fingerprint would make the
// file re-encrypt once it is restored (move-out). Its row is a plain delete.
private const val D_IS_DONOR =
    "d.isVault = 0 AND NOT EXISTS (SELECT 1 FROM vault_item dvi " +
        "WHERE dvi.state = 'ENCRYPTED' AND dvi.originalMediaId = d.id " +
        "AND dvi.originalFingerprint = d.fingerprint)"

// The same donor rule for the twin joins, correlated through `mt.mediaId` (== d.id) instead of
// `d.id`: SQLite then evaluates the NOT EXISTS only for rows that matched the tag join, not for
// every same-fingerprint pair (an index of look-alikes has thousands per row). Vault rows have
// negative ids, so `d.id > 0` is the vault exclusion: unlike `d.isVault = 0` it is answered by the
// (volumeName, fingerprint) index alone, without reading every look-alike's row.
private const val D_IS_DONOR_AFTER_TAGS =
    "d.id > 0 AND NOT EXISTS (SELECT 1 FROM vault_item dvi " +
        "WHERE dvi.state = 'ENCRYPTED' AND dvi.originalMediaId = mt.mediaId " +
        "AND dvi.originalFingerprint = d.fingerprint)"
private const val M_IS_DONOR =
    "m.isVault = 0 AND NOT EXISTS (SELECT 1 FROM vault_item mvi " +
        "WHERE mvi.state = 'ENCRYPTED' AND mvi.originalMediaId = m.id " +
        "AND mvi.originalFingerprint = m.fingerprint)"

/**
 * Every query that shows, counts or searches pictures takes `revealedIds` (the strict private
 * rule, [VISIBLE]); the private browse queries are inclusive and don't.
 */
@Dao
interface MediaDao {

    /** `PRAGMA wal_checkpoint(...)`: the first column is the busy flag (see [checkpointUntilTruncated]). */
    @RawQuery
    suspend fun walCheckpoint(query: SupportSQLiteQuery): Int

    @Query(
        "SELECT $ROW_COLUMNS $FROM_WITH_FAVORITES WHERE $VISIBLE AND $FILTER AND $TYPE_MATCH $NEWEST_FIRST",
    )
    fun paged(
        bucketId: Long?,
        favoritesOnly: Boolean,
        revealedIds: List<Long>,
        mediaType: Int? = null,
    ): PagingSource<Int, MediaWithFavorite>

    /** Number of visible items ordered before (sortKey, id) — the item's index in [paged]. */
    @Query(
        "SELECT COUNT(*) $FROM_WITH_FAVORITES WHERE $VISIBLE AND $FILTER AND $TYPE_MATCH AND $BEFORE",
    )
    suspend fun countBefore(
        bucketId: Long?,
        favoritesOnly: Boolean,
        sortKey: Long,
        id: Long,
        revealedIds: List<Long>,
        mediaType: Int? = null,
    ): Int

    /** Tag search, newest first: the same order as every grid. */
    @Query(
        "SELECT $ROW_COLUMNS $FROM_WITH_FAVORITES WHERE $VISIBLE AND $HAS_ALL_TAGS " +
            "AND $TYPE_MATCH $NEWEST_FIRST",
    )
    fun pagedTagged(
        tagIds: List<Long>,
        tagCount: Int,
        revealedIds: List<Long>,
        mediaType: Int? = null,
    ): PagingSource<Int, MediaWithFavorite>

    /** Number of matches ordered before (sortKey, id) — the item's index in [pagedTagged]. */
    @Query(
        "SELECT COUNT(*) FROM media m WHERE $VISIBLE AND $HAS_ALL_TAGS AND $TYPE_MATCH " +
            "AND $BEFORE",
    )
    suspend fun countBeforeTagged(
        tagIds: List<Long>,
        tagCount: Int,
        sortKey: Long,
        id: Long,
        revealedIds: List<Long>,
        mediaType: Int? = null,
    ): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM media m WHERE m.id = :mediaId AND $VISIBLE " +
            "AND $HAS_ALL_TAGS AND $TYPE_MATCH)",
    )
    suspend fun matchesTags(
        mediaId: Long,
        tagIds: List<Long>,
        tagCount: Int,
        revealedIds: List<Long>,
        mediaType: Int? = null,
    ): Boolean

    @Query(
        "SELECT EXISTS(SELECT 1 FROM media m WHERE m.id = :mediaId AND $VISIBLE " +
            "AND $TYPE_MATCH)",
    )
    suspend fun isVisible(mediaId: Long, revealedIds: List<Long>, mediaType: Int? = null): Boolean

    /** Veil Keys' Browse private (spec §3.5): inclusive, newest first. */
    @Query(
        "SELECT $ROW_COLUMNS $FROM_WITH_FAVORITES WHERE $SHOWN AND $PRIVATE_MATCH " +
            "AND $TYPE_MATCH $NEWEST_FIRST",
    )
    fun pagedPrivate(tagId: Long?, mediaType: Int? = null): PagingSource<Int, MediaWithFavorite>

    /** The item's index in [pagedPrivate]. */
    @Query(
        "SELECT COUNT(*) FROM media m WHERE $SHOWN AND $PRIVATE_MATCH AND $TYPE_MATCH AND $BEFORE",
    )
    suspend fun countBeforePrivate(
        tagId: Long?,
        sortKey: Long,
        id: Long,
        mediaType: Int? = null,
    ): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM media m WHERE m.id = :mediaId AND $SHOWN " +
            "AND $PRIVATE_MATCH AND $TYPE_MATCH)",
    )
    suspend fun matchesPrivate(mediaId: Long, tagId: Long?, mediaType: Int? = null): Boolean

    @Query("SELECT * FROM media WHERE id = :id")
    suspend fun get(id: Long): MediaEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE mediaId = :mediaId)")
    suspend fun isFavorite(mediaId: Long): Boolean

    // SQLite returns the bare columns (bucketName, uri) from the row holding MAX(sortKey):
    // the cover is the newest visible photo.
    @Query(
        "SELECT m.bucketId AS bucketId, m.bucketName AS bucketName, m.uri AS coverUri, " +
            "COUNT(*) AS count, MAX(m.sortKey) AS latest FROM media m WHERE $VISIBLE " +
            "GROUP BY m.bucketId ORDER BY latest DESC",
    )
    fun folders(revealedIds: List<Long>): Flow<List<FolderRow>>

    @Query(
        "SELECT COUNT(*) AS count, m.uri AS coverUri, MAX(m.sortKey) AS latest " +
            "$FROM_WITH_FAVORITES " +
            "WHERE $VISIBLE AND (:favoritesOnly = 0 OR f.mediaId IS NOT NULL)",
    )
    fun collection(favoritesOnly: Boolean, revealedIds: List<Long>): Flow<CollectionRow>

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

    @Query("SELECT m.uri, m.mimeType FROM media m WHERE m.id IN (:ids) AND $VISIBLE $NEWEST_FIRST")
    suspend fun visibleShareRows(ids: List<Long>, revealedIds: List<Long>): List<ShareRow>

    /** Veil Keys: every shown item with a private tag (vault items always have one), revealed or not. */
    @Query(
        "SELECT m.uri, m.mimeType FROM media m WHERE m.id IN (:ids) AND $SHOWN " +
            "AND $HAS_PRIVATE_TAGS $NEWEST_FIRST",
    )
    suspend fun privateShareRows(ids: List<Long>): List<ShareRow>

    @Query("SELECT m.id FROM media m WHERE m.id IN (:ids) AND $VISIBLE")
    suspend fun visibleIds(ids: List<Long>, revealedIds: List<Long>): List<Long>

    // --- Sync. Upsert (INSERT … ON CONFLICT UPDATE), never REPLACE:
    // REPLACE deletes first and would cascade favorites.

    @Upsert
    suspend fun upsert(rows: List<MediaEntity>)

    @Query("SELECT id, volumeName, fingerprint, isAvailable FROM media WHERE id IN (:ids)")
    suspend fun identities(ids: List<Long>): List<MediaIdentity>

    /**
     * Writes MediaStore rows. Private tags only ever move towards more hiding:
     *
     * - A row whose ID is indexed for another volume, or (with [verify]) with another fingerprint,
     *   may be another picture reusing the ID: the old row is dropped first, so its favorite,
     *   trash-log entry and regular tags cascade instead of moving. Its **private** tags stay on
     *   the ID (an edit and a reuse look alike; hiding a picture is the safe mistake), and are
     *   carried and pushed to its twins like any dropped row's ([dropKeepingPrivateTags]).
     * - With [trustAvailable] (the cursor has the current version but a partial grant hid some
     *   rows from its check) only rows indexed as unavailable compare fingerprints: available
     *   ones were checked, and an edit by another app keeps their app data.
     * - Carrying: dropped rows' **private** tags are always carried; with [verify] (a volume whose
     *   cursor doesn't vouch for the MediaStore version) their regular tags too.
     * - Inheriting private tags, in every store: a new or reused ID, or a known one whose
     *   fingerprint changed (a file indexed before it was complete), inherits the private tags
     *   carried for its fingerprint and those of an unavailable row with its fingerprint (a
     *   photo moved outside a partial grant), on any volume. An identical copy is hidden too:
     *   the safe mistake.
     * - With [verify] a new or reused ID also inherits the regular tags carried on its volume and
     *   every tag of another indexed row with its fingerprint on its volume (the old row of a
     *   picture whose ID changed, still indexed while the scan runs).
     *
     * [rows] stay within one sync batch (≤ 500), far below SQLite's parameter limit.
     */
    @Transaction
    suspend fun store(rows: List<MediaEntity>, verify: Boolean, trustAvailable: Boolean = false) {
        if (rows.isEmpty()) return
        val known = identities(rows.map { it.id }).associateBy { it.id }
        val reused = rows.filter { row ->
            val old = known[row.id] ?: return@filter false
            val compare = verify && !(trustAvailable && old.isAvailable)
            old.volumeName != row.volumeName || (compare && old.fingerprint != row.fingerprint)
        }.map { it.id }
        val keptPrivate = if (reused.isEmpty()) emptyList() else privateTagsOf(reused)
        if (reused.isNotEmpty()) {
            sharePrivateTagsWithTwins(reused)
            if (verify) carryTags(reused) else carryPrivateTags(reused)
            delete(reused)
        }
        upsert(rows)
        if (keptPrivate.isNotEmpty()) insertMediaTags(keptPrivate)
        val fresh = rows.filter { it.id !in known }.map { it.id } + reused
        val reusedIds = reused.toHashSet()
        val refingerprinted = rows.filter { row ->
            val old = known[row.id]
            old != null && row.id !in reusedIds && old.fingerprint != row.fingerprint
        }.map { it.id }
        val hidable = fresh + refingerprinted
        if (hidable.isNotEmpty()) {
            if (hasCarriedPrivateTags()) inheritCarriedPrivateTags(hidable)
            inheritPrivateTagsOfUnavailableTwins(hidable)
        }
        if (verify && fresh.isNotEmpty()) {
            inheritCarriedRegularTags(fresh)
            inheritTwinTags(fresh)
        }
    }

    @Query(
        "SELECT mt.mediaId, mt.tagId FROM media_tags mt JOIN tags t ON t.id = mt.tagId " +
            "WHERE mt.mediaId IN (:ids) AND t.isPrivate = 1",
    )
    suspend fun privateTagsOf(ids: List<Long>): List<MediaTagEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMediaTags(rows: List<MediaTagEntity>)

    // Zero-byte rows (pending or broken files) share one fingerprint: they never carry or inherit.
    @Query(
        "INSERT OR IGNORE INTO carried_tags (volumeName, fingerprint, tagId) " +
            "SELECT m.volumeName, m.fingerprint, mt.tagId FROM media m " +
            "JOIN media_tags mt ON mt.mediaId = m.id WHERE m.id IN (:ids) AND m.size > 0 " +
            "AND $M_IS_DONOR",
    )
    suspend fun carryTags(ids: List<Long>)

    @Query(
        "INSERT OR IGNORE INTO carried_tags (volumeName, fingerprint, tagId) " +
            "SELECT m.volumeName, m.fingerprint, mt.tagId FROM media m " +
            "JOIN media_tags mt ON mt.mediaId = m.id JOIN tags t ON t.id = mt.tagId " +
            "WHERE m.id IN (:ids) AND m.size > 0 AND t.isPrivate = 1 AND $M_IS_DONOR",
    )
    suspend fun carryPrivateTags(ids: List<Long>)

    /** Private tags match by fingerprint alone, on any volume. */
    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT n.id, c.tagId " +
            "FROM media n JOIN carried_tags c ON c.fingerprint = n.fingerprint " +
            "JOIN tags t ON t.id = c.tagId " +
            "WHERE n.id IN (:ids) AND n.size > 0 AND t.isPrivate = 1 AND n.isVault = 0",
    )
    suspend fun inheritCarriedPrivateTags(ids: List<Long>)

    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT n.id, c.tagId " +
            "FROM media n JOIN carried_tags c ON c.volumeName = n.volumeName " +
            "AND c.fingerprint = n.fingerprint JOIN tags t ON t.id = c.tagId " +
            "WHERE n.id IN (:ids) AND n.size > 0 AND t.isPrivate = 0 AND n.isVault = 0",
    )
    suspend fun inheritCarriedRegularTags(ids: List<Long>)

    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT n.id, mt.tagId " +
            "FROM media n JOIN media d ON d.volumeName = n.volumeName " +
            "AND d.fingerprint = n.fingerprint AND d.id != n.id " +
            "JOIN media_tags mt ON mt.mediaId = d.id WHERE n.id IN (:ids) AND n.size > 0 " +
            "AND n.isVault = 0 AND $D_IS_DONOR_AFTER_TAGS",
    )
    suspend fun inheritTwinTags(ids: List<Long>)

    /**
     * Gives [ids]' private tags to every other indexed row with the same fingerprint, on any
     * volume, before they're dropped: a copy indexed in an earlier pass (a move split across
     * syncs) is no longer new and would never inherit.
     */
    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT n.id, mt.tagId " +
            "FROM media d JOIN media n ON n.fingerprint = d.fingerprint AND n.id != d.id " +
            "JOIN media_tags mt ON mt.mediaId = d.id JOIN tags t ON t.id = mt.tagId " +
            "WHERE d.id IN (:ids) AND d.size > 0 AND t.isPrivate = 1 AND n.isVault = 0 " +
            "AND $D_IS_DONOR_AFTER_TAGS",
    )
    suspend fun sharePrivateTagsWithTwins(ids: List<Long>)

    // CROSS JOIN fixes the order: from the (few) private assignments of unavailable rows, never a
    // media scan per new ID.
    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT n.id, mt.tagId " +
            "FROM tags t CROSS JOIN media_tags mt CROSS JOIN media d CROSS JOIN media n " +
            "WHERE t.isPrivate = 1 AND mt.tagId = t.id AND d.id = mt.mediaId " +
            "AND d.isAvailable = 0 AND d.size > 0 AND n.fingerprint = d.fingerprint " +
            "AND n.id != d.id AND n.id IN (:ids) AND n.size > 0 AND n.isVault = 0 " +
            "AND $D_IS_DONOR",
    )
    suspend fun inheritPrivateTagsOfUnavailableTwins(ids: List<Long>)

    @Query(
        "SELECT EXISTS(SELECT 1 FROM carried_tags c JOIN tags t ON t.id = c.tagId " +
            "WHERE t.isPrivate = 1)",
    )
    suspend fun hasCarriedPrivateTags(): Boolean

    /** Deletes rows a verifying sync no longer finds, keeping all their tags for a later match. */
    @Transaction
    suspend fun dropKeepingTags(ids: List<Long>) {
        sharePrivateTagsWithTwins(ids)
        carryTags(ids)
        delete(ids)
    }

    /**
     * Deletes rows that are gone, keeping their private tags: carried for a later match and
     * pushed to the indexed rows with their fingerprint.
     */
    @Transaction
    suspend fun dropKeepingPrivateTags(ids: List<Long>) {
        sharePrivateTagsWithTwins(ids)
        carryPrivateTags(ids)
        delete(ids)
    }

    /**
     * Forgets the regular tags carried on [volume], once a full-access verifying sync matched
     * every present row. Carried **private** tags are never forgotten here: a picture MediaStore
     * re-indexes late must still come back private. They go only with their tag (cascade).
     */
    @Query(
        "DELETE FROM carried_tags WHERE volumeName = :volume " +
            "AND tagId IN (SELECT id FROM tags WHERE isPrivate = 0)",
    )
    suspend fun forgetCarriedRegularTags(volume: String)

    @Query("SELECT * FROM carried_tags ORDER BY tagId")
    suspend fun carriedTags(): List<CarriedTagEntity>

    @Query("SELECT id FROM media WHERE volumeName = :volume AND isVault = 0")
    suspend fun idsIn(volume: String): List<Long>

    @Query("SELECT id FROM media WHERE volumeName = :volume AND isAvailable = 0 AND isVault = 0")
    suspend fun unavailableIdsIn(volume: String): List<Long>

    // Vault rows have no MediaStore volume to re-read: refresh skips them.
    @Query("SELECT id, volumeName FROM media WHERE id IN (:ids) AND isVault = 0")
    suspend fun volumesOf(ids: List<Long>): List<MediaVolume>

    @Query("DELETE FROM media WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)

    @Query(
        "UPDATE media SET isAvailable = :available " +
            "WHERE id IN (:ids) AND isAvailable != :available",
    )
    suspend fun setAvailable(ids: List<Long>, available: Boolean)

    @Query(
        "UPDATE media SET isAvailable = 1 " +
            "WHERE volumeName = :volume AND isAvailable = 0 AND isVault = 0",
    )
    suspend fun markVolumeAvailable(volume: String)

    @Query(
        "UPDATE media SET isAvailable = 0 " +
            "WHERE volumeName NOT IN (:mounted) AND isAvailable = 1 AND isVault = 0",
    )
    suspend fun markOtherVolumesUnavailable(mounted: List<String>)
}
