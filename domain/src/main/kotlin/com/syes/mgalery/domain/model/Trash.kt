package com.syes.mgalery.domain.model

/** What a [ConsentRequest] does once approved. */
enum class ConsentKind { TRASH, RESTORE, DELETE }

/**
 * A MediaStore write that needs the user's approval (MANAGE_MEDIA approves it silently).
 * Opaque to the domain: `:data` wraps the system request and the UI launches it.
 */
interface ConsentRequest {
    val kind: ConsentKind
    val mediaIds: List<Long>
}
