package com.syes.mgalery.domain.model

/**
 * What a [ConsentRequest] does once approved. [VAULT_ORIGINALS] deletes the ORIGINALS of items the
 * vault already encrypted; it belongs to the vault flow only, never to the bin's.
 */
enum class ConsentKind { TRASH, RESTORE, DELETE, VAULT_ORIGINALS }

/**
 * A MediaStore write that needs the user's approval (MANAGE_MEDIA approves it silently).
 * Opaque to the domain: `:data` wraps the system request and the UI launches it.
 */
interface ConsentRequest {
    val kind: ConsentKind
    val mediaIds: List<Long>
}
