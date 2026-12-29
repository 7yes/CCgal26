package com.syes.mgalery.core.vault

import android.util.Log
import com.syes.mgalery.data.vault.VaultMoveScheduler
import com.syes.mgalery.data.vault.VaultSweeper
import com.syes.mgalery.di.ApplicationScope
import com.syes.mgalery.domain.usecase.vault.VaultCoordinator
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Once per process start: sweeps the vault files the database does not know (a crash's leftovers),
 * and when the journal still holds QUEUED or RUNNING moves (a crash, a kill, a reboot) schedules
 * the vault worker again, so an interrupted move resumes by itself. Then reconciles: the vault
 * items that carry no private tag come back out (see `VaultCoordinator.reconcile`).
 */
@Singleton
class VaultMoveRecovery @Inject constructor(
    private val scheduler: VaultMoveScheduler,
    private val sweeper: VaultSweeper,
    private val coordinator: VaultCoordinator,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            // Sweep first: nothing is running yet, and what the journal knows is kept.
            sweeper.sweepQuietly()
            try {
                scheduler.scheduleIfPending()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not check for pending vault moves", e)
            }
            // Last: a vault item whose private tag is gone (a restore deferred, failed or never
            // asked for) is queued to come back out; never forgotten across restarts.
            coordinator.reconcile()
        }
    }

    private companion object {
        const val TAG = "VaultMoveRecovery"
    }
}
