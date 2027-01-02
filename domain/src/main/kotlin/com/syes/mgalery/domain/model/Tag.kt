package com.syes.mgalery.domain.model

/**
 * A tag (spec §4.2). Regular or private, fixed at creation. Built-in tags ("Private") can't be
 * renamed or deleted.
 */
data class Tag(val id: Long, val name: String, val isPrivate: Boolean, val isBuiltIn: Boolean) {
    companion object {
        /** The built-in "Private" tag: seeded with this ID on every database. */
        const val PRIVATE_ID: Long = 1L
    }
}

/** A tag with how many visible pictures carry it (Tag manager). */
data class TagWithCount(val tag: Tag, val count: Int)

/** Which tags a screen lists. M3 screens list [REGULAR] only; M4 adds private ones. */
enum class TagScope {
    REGULAR,
    PRIVATE,
    ALL,
}

/** How many of the pictures a tag picker edits carry a tag (spec §6.3, 1..n photos). */
enum class TagCheck {
    ALL,
    SOME,
    NONE,
    ;

    companion object {
        fun of(tagged: Int, total: Int): TagCheck = when {
            tagged <= 0 -> NONE
            tagged >= total -> ALL
            else -> SOME
        }
    }
}

/** Why a tag name was refused (spec §3.3, §7). */
enum class TagNameError {
    EMPTY,
    TOO_LONG,
    DUPLICATE,
}

/** Outcome of creating or renaming a tag. */
sealed interface TagEditResult {
    data class Saved(val tag: Tag) : TagEditResult

    data class InvalidName(val error: TagNameError) : TagEditResult

    /** The built-in tag, or a tag that no longer exists. */
    data object NotAllowed : TagEditResult
}
