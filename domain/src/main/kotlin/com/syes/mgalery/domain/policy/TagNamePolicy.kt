package com.syes.mgalery.domain.policy

import com.syes.mgalery.domain.model.TagNameError
import java.text.Normalizer

/** Result of [TagNamePolicy.validate]: the cleaned name, or why it's refused. */
sealed interface TagNameCheck {
    data class Valid(val name: String) : TagNameCheck

    data class Invalid(val error: TagNameError) : TagNameCheck
}

/** Spec §3.3: tag names are trimmed, 1–40 characters long, and unique ignoring case. */
object TagNamePolicy {
    const val MAX_LENGTH = 40

    /** The built-in private tag's name: always taken, even when the caller's list omits it. */
    const val BUILT_IN_PRIVATE_NAME = "Private"

    /**
     * Validates [name] against the names of every other tag ([existing], private ones included:
     * names are unique across both kinds). Length counts Unicode code points, so an emoji is one
     * character. The database's NOCASE index only folds ASCII; this check is the stricter one.
     *
     * The name is [clean]ed first, and the cleaned name is the one to store.
     */
    fun validate(name: String, existing: Collection<String>): TagNameCheck {
        val cleaned = clean(name)
        val length = cleaned.codePointCount(0, cleaned.length)
        val taken = (existing + BUILT_IN_PRIVATE_NAME).any {
            clean(it).equals(cleaned, ignoreCase = true)
        }
        return when {
            length == 0 -> TagNameCheck.Invalid(TagNameError.EMPTY)
            length > MAX_LENGTH -> TagNameCheck.Invalid(TagNameError.TOO_LONG)
            taken -> TagNameCheck.Invalid(TagNameError.DUPLICATE)
            else -> TagNameCheck.Valid(cleaned)
        }
    }

    /**
     * [name] as it would be stored: composed to Unicode NFC ("e" + combining accent and "é" are
     * one name), control characters (a line break, a tab) turned into spaces, then trimmed. Also
     * the form to compare typed text with stored names.
     */
    fun clean(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFC)
        .map { if (Character.isISOControl(it)) ' ' else it }
        .joinToString(separator = "")
        .trim()
}
