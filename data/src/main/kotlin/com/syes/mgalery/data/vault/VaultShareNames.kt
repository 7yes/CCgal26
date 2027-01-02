package com.syes.mgalery.data.vault

private const val MAX_NAME = 120
private const val MAX_EXTENSION = 12
private const val FALLBACK_NAME = "item"

/**
 * The real name of a vault item as it may travel in a share URI and a `DISPLAY_NAME` column: path
 * separators, control characters, line/paragraph separators and invisible format characters (the
 * bidirectional overrides U+202A..202E and U+2066..2069, the marks U+200E/F, zero-width joiners...)
 * become `_`, so a receiving app can neither build a path out of it nor show a name that reads
 * differently from what it is. Surrounding blanks go, a name of nothing but dots or blanks becomes a
 * neutral one, and a long name is cut in the middle so the extension survives (never between the two
 * halves of a surrogate pair).
 */
internal fun sanitizeShareName(name: String): String {
    val cleaned = buildString(name.length) {
        // Blanks at the ends go first: a trailing newline must not turn into a visible `_`.
        for (c in name.trim()) append(if (c.isUnsafeInName()) '_' else c)
    }
    if (cleaned.isEmpty() || cleaned.all { it == '.' }) return FALLBACK_NAME
    if (cleaned.length <= MAX_NAME) return cleaned
    val dot = cleaned.lastIndexOf('.')
    val extension =
        if (dot > 0 && cleaned.length - dot <= MAX_EXTENSION) cleaned.substring(dot) else ""
    var head = cleaned.substring(0, MAX_NAME - extension.length)
    // A cut between the halves of a surrogate pair leaves a lone high surrogate: drop it.
    if (head.isNotEmpty() && head.last().isHighSurrogate()) head = head.dropLast(1)
    return head.trimEnd() + extension
}

private fun Char.isUnsafeInName(): Boolean {
    if (this == '/' || this == '\\' || isISOControl()) return true
    return when (Character.getType(this)) {
        Character.FORMAT.toInt(),
        Character.LINE_SEPARATOR.toInt(),
        Character.PARAGRAPH_SEPARATOR.toInt(),
        -> true

        else -> false
    }
}
