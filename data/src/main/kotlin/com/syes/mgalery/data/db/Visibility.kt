package com.syes.mgalery.data.db

/**
 * The gallery's visibility rule for a `media m` row, shared by every query that shows, counts or
 * searches pictures (timeline, albums, tag counts, tag search). M4 adds the strict private-tag
 * fragment (spec §5.2) here, in one place.
 */
internal const val VISIBLE = "m.isTrashed = 0 AND m.isAvailable = 1"
