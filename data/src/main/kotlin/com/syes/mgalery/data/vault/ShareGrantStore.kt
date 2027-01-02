package com.syes.mgalery.data.vault

import android.os.SystemClock
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The in-memory table behind the share provider (plan §5.7): a random token per item of one
 * share, valid for [ttl] from creation, forgotten when the process dies (nothing is persisted:
 * a token never outlives the process that issued it) and bounded by [maxGrants].
 *
 * A grant binds ONE token to ONE vault item (`token -> {itemId, name, mime, size}`); there is no
 * way to reach another item with it. Everything here is `internal`: only [RoomVaultShareGrants]
 * (which issues, after checking the gate), [TokenGatedVaultShareSource] (which resolves) and the
 * vault repository (which revokes what it deletes) touch the store. Nothing here is ever logged: no token, no name.
 */
@Singleton
class ShareGrantStore internal constructor(
    /** Milliseconds on a MONOTONIC clock: a wall-clock change can neither extend nor cut a grant. */
    private val monotonicMillis: () -> Long,
    private val ttl: Duration,
    private val maxGrants: Int,
    private val random: SecureRandom,
) {
    @Inject
    constructor() :
        this(SystemClock::elapsedRealtime, DEFAULT_TTL, DEFAULT_MAX_GRANTS, SecureRandom())

    internal constructor(monotonicMillis: () -> Long, ttl: Duration, maxGrants: Int) :
        this(monotonicMillis, ttl, maxGrants, SecureRandom())

    /** What a token stands for. [name] is the real name from the encrypted blob, already sanitised. */
    internal class Grant(
        val itemId: Long,
        val name: String,
        val mimeType: String,
        val size: Long,
        val expiresAtMillis: Long,
    ) {
        override fun toString(): String = "Grant(<redacted>)"
    }

    private val lock = Any()

    // Insertion order = age order, which is what eviction needs.
    private val grants = LinkedHashMap<String, Grant>()

    internal val size: Int get() = synchronized(lock) { grants.size }

    /** Issues a fresh 128-bit token for [itemId]; the caller has already checked the vault gate. */
    internal fun issue(itemId: Long, name: String, mimeType: String, size: Long): String =
        synchronized(lock) {
            val now = monotonicMillis()
            if (grants.size >= maxGrants) {
                // Expired grants first: a live one is only lost when the cap is truly reached.
                grants.values.removeAll { it.expiresAtMillis <= now }
                val iterator = grants.entries.iterator()
                while (grants.size >= maxGrants && iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            var token: String
            do {
                token = newToken()
            } while (grants.containsKey(token))
            grants[token] = Grant(itemId, name, mimeType, size, now + ttl.toMillis())
            token
        }

    /** The live grant of [token], or null for an unknown, malformed or expired one (indistinguishable). */
    internal fun lookup(token: String): Grant? {
        if (!isWellFormed(token)) return null
        return synchronized(lock) {
            val grant = grants[token] ?: return@synchronized null
            if (grant.expiresAtMillis <= monotonicMillis()) {
                grants.remove(token)
                null
            } else {
                grant
            }
        }
    }

    /** Drops every grant of [itemIds] (an item deleted for good). */
    internal fun revoke(itemIds: Collection<Long>) {
        if (itemIds.isEmpty()) return
        val ids = itemIds.toSet()
        synchronized(lock) { grants.values.removeAll { it.itemId in ids } }
    }

    /** Drops exactly these tokens (a share that failed half way). */
    internal fun revokeTokens(tokens: Collection<String>) {
        if (tokens.isEmpty()) return
        synchronized(lock) { tokens.forEach { grants.remove(it) } }
    }

    internal fun clear() = synchronized(lock) { grants.clear() }

    private fun newToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return ENCODER.encodeToString(bytes)
    }

    private fun isWellFormed(token: String): Boolean =
        token.length == TOKEN_LENGTH && token.all { it.isUrlSafeBase64() }

    private fun Char.isUrlSafeBase64(): Boolean =
        this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' || this == '-' || this == '_'

    internal companion object {
        val DEFAULT_TTL: Duration = Duration.ofMinutes(10)

        /** Several maximum-size shares in a row; still a trivial table. */
        const val DEFAULT_MAX_GRANTS = 2_000

        /** 128 bits. */
        private const val TOKEN_BYTES = 16
        private const val TOKEN_LENGTH = 22
        private val ENCODER = Base64.getUrlEncoder().withoutPadding()
    }
}
