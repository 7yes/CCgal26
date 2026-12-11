package com.syes.mgalery.data.db

/** A `media m` row the gallery can show at all: not in the bin, readable now. */
internal const val SHOWN = "m.isTrashed = 0 AND m.isAvailable = 1"

/**
 * Veil's strict private rule (spec §3.4, §5.2): no private tag on the row outside `:revealedIds`.
 * `VisibilityPolicy` in `:domain` is the same rule (PrivateVisibilityTest checks they agree).
 * Every query using it takes `revealedIds: List<Long>`; an empty list reveals nothing.
 */
internal const val NOT_HIDDEN =
    "NOT EXISTS (SELECT 1 FROM media_tags vmt JOIN tags vt ON vt.id = vmt.tagId " +
        "WHERE vmt.mediaId = m.id AND vt.isPrivate = 1 AND vt.id NOT IN (:revealedIds))"

/**
 * The gallery's visibility rule, shared by every query that shows, counts, covers or searches
 * pictures (timeline, albums, tag counts, tag search, positions, share).
 */
internal const val VISIBLE = "$SHOWN AND $NOT_HIDDEN"

/** Whether the row carries any private tag (the 🔒 badge). */
internal const val HAS_PRIVATE_TAGS =
    "EXISTS (SELECT 1 FROM media_tags pmt JOIN tags pt ON pt.id = pmt.tagId " +
        "WHERE pmt.mediaId = m.id AND pt.isPrivate = 1)"

/**
 * Veil Keys' inclusive browse (spec §3.5): any private tag when `:tagId` is null, else that tag,
 * whatever other private tags the row has. `PrivateBrowserPolicy` is the same rule.
 */
internal const val PRIVATE_MATCH =
    "EXISTS (SELECT 1 FROM media_tags bmt JOIN tags bt ON bt.id = bmt.tagId " +
        "WHERE bmt.mediaId = m.id AND bt.isPrivate = 1 AND (:tagId IS NULL OR bt.id = :tagId))"
