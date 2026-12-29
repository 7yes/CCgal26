package com.syes.mgalery.data.vault

import android.util.Log
import com.syes.mgalery.data.db.VaultDao
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Cleans up the vault files a crash left behind. */
interface VaultSweeper {
    /** Never throws (cleanup only). */
    suspend fun sweepQuietly()
}

/**
 * Deletes the vault files the database does not know, at process start and after a worker pass.
 * The known names come from the DAO (committed items AND journal jobs, plus the journal's tmp
 * files); never `allowDeleteAll`, and `VaultStorage.sweep` keeps young files.
 */
class RoomVaultSweeper @Inject constructor(
    private val dao: VaultDao,
    private val storage: VaultStorage,
) : VaultSweeper {
    suspend fun sweep(): VaultStorage.SweepResult = withContext(Dispatchers.IO) {
        storage.sweep(
            knownItemNames = dao.fileNames(),
            knownThumbNames = dao.thumbNames(),
            knownTmpNames = dao.knownTmpNames(),
        )
    }

    override suspend fun sweepQuietly() {
        try {
            sweep()
            // Also the retry of a truncating checkpoint a busy reader refused earlier (it holds the
            // deleted originals' names in the log): every worker pass and every process start.
            dao.scrubWal()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Vault sweep failed (${e.javaClass.simpleName})")
        }
    }

    private companion object {
        const val TAG = "VaultSweeper"
    }
}
