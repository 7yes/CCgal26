package com.syes.mgalery.domain.policy

/**
 * Veil's strict rule (spec §3.4): a picture is visible only when every private tag on it is in the
 * effective revealed set. Pictures without private tags are always visible. The SQL in `:data`
 * (`NOT_HIDDEN`) implements the same rule; DAO tests check the two agree.
 */
object VisibilityPolicy {
    fun isVisible(privateTagIds: Set<Long>, revealedIds: Set<Long>): Boolean =
        revealedIds.containsAll(privateTagIds)
}

/**
 * Veil Keys' inclusive browse (spec §3.5): "All private" ([filterTagId] null) matches any picture
 * with a private tag; one tag matches every picture carrying it, whatever its other private tags.
 */
object PrivateBrowserPolicy {
    fun matches(privateTagIds: Set<Long>, filterTagId: Long?): Boolean =
        if (filterTagId == null) privateTagIds.isNotEmpty() else filterTagId in privateTagIds
}
