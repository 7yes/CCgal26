package com.syes.mgalery.domain.usecase.vault

import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.VaultMoveOutOutcome
import com.syes.mgalery.domain.model.VaultStatus
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.repository.VaultRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The vault is tag-driven (plan §5.6): the first private tag on a picture moves it into the vault,
 * removing its last private tag moves it back out. The tag use cases (`AssignTags`, `RemoveTags`,
 * `DeleteTag`) call the coordinator, so every screen that edits tags triggers the vault the same
 * way; the vault itself (`VaultRepository`) knows nothing about tags.
 *
 * Nothing here ever deletes an original (that needs the user's consent, see the "Finish securing"
 * banner), and nothing here resets a restore's attempts (only an explicit user action does). A
 * failure of the vault side never undoes or fails the tag change: the next [reconcile] (app start,
 * after every worker pass, after a tag change) finds the items without a private tag again.
 */
@Singleton
class VaultCoordinator @Inject constructor(
    private val vault: VaultRepository,
    private val tags: TagRepository,
) {
    /** One reconcile at a time: two at once would both ask the same items to restore. */
    private val reconcileLock = Mutex()

    /** What the app is moving now and what waits for the user (progress and attention UI). */
    val status: Flow<VaultStatus> = vault.observeOverview().map(VaultStatus::of)

    /**
     * Taken BEFORE tags are assigned: the pictures of [mediaIds] that the assignment makes private,
     * i.e. the ones without any private tag now, when [tagIds] holds a private tag. Pictures that
     * already were private (made before the vault existed) are not in it: securing those is the
     * explicit "Secure existing private items" action, never a side effect.
     */
    suspend fun candidatesToSecure(
        mediaIds: Collection<Long>,
        tagIds: Collection<Long>,
    ): List<Long> {
        val ids = mediaIds.filter { it > 0 }.distinct()
        if (ids.isEmpty() || tagIds.isEmpty()) return emptyList()
        val privateIds = tags.tags(TagScope.PRIVATE).first().mapTo(HashSet()) { it.id }
        if (tagIds.none { it in privateIds }) return emptyList()
        return vault.withoutPrivateTag(ids)
    }

    /**
     * Queues [candidates] (from [candidatesToSecure]) to move into the vault, AFTER the tags were
     * assigned. A failure is quiet: the picture keeps its private tag and stays an ordinary
     * private picture, which the explicit "Secure existing private items" action finds.
     */
    suspend fun secure(candidates: List<Long>) {
        if (candidates.isEmpty()) return
        try {
            vault.enqueueMoveIn(candidates)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // See above.
        }
    }

    /**
     * Brings back every vault item that has no private tag (a tag removal, a deleted tag, a
     * deferred or exhausted earlier attempt). Safe to call at any time and from anywhere; never
     * throws (other than a cancellation). A still-deferred item shows in `deferred`.
     */
    suspend fun reconcile(): VaultMoveOutOutcome = reconcileLock.withLock {
        try {
            vault.reconcile()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            VaultMoveOutOutcome(0)
        }
    }

    /**
     * The user's explicit retry of the restores that ran out of attempts. Nothing else resets
     * attempts. Quiet on failure.
     */
    suspend fun retryStalledRestores(): VaultMoveOutOutcome = reconcileLock.withLock {
        try {
            vault.retryStalledRestores()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            VaultMoveOutOutcome(0)
        }
    }

    /**
     * For the delete-tag confirmation: how many vault items lose their last private tag when
     * [tagId] is deleted, and so come out of the vault. Zero when it cannot be told.
     */
    suspend fun restoredByDeleting(tagId: Long): Int = try {
        vault.restoredIfTagDeleted(tagId)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0
    }

    /**
     * The user granted the location permission: the moves that waited for it run now. Quiet on
     * failure (they run again at the next start).
     */
    suspend fun locationAccessGranted() {
        try {
            vault.resumePending()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // See above.
        }
    }
}
