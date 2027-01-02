package com.syes.mgalery.data.db

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Truncating checkpoint attempts before a busy log is left for a later pass. */
internal const val WAL_SCRUB_ATTEMPTS = 3

internal const val WAL_SCRUB_RETRY_DELAY_MS = 100L

/**
 * Folds the write-ahead log into the main file and truncates it, so a deleted row's old page images
 * (the real name and folder of an original) do not stay in `-wal` and the main file holds the pages
 * `secure_delete` already zeroed. [checkpoint] runs the `PRAGMA wal_checkpoint(TRUNCATE)` query and
 * answers its FIRST column: 0 when it completed, 1 when a reader (Paging, a Flow) held the log
 * (SQLite then truncated nothing). A busy answer is retried a few times with a short delay, off the
 * main thread. Returns whether the log was truncated; false means "run it again later" (the vault
 * sweeper, the next sync). Never throws except for cancellation. Never call inside a transaction.
 */
internal suspend fun checkpointUntilTruncated(
    checkpoint: suspend (SupportSQLiteQuery) -> Int,
): Boolean = withContext(Dispatchers.IO) {
    repeat(WAL_SCRUB_ATTEMPTS) { attempt ->
        val busy = try {
            checkpoint(SimpleSQLiteQuery("PRAGMA wal_checkpoint(TRUNCATE)"))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext false
        }
        if (busy == 0) return@withContext true
        if (attempt < WAL_SCRUB_ATTEMPTS - 1) delay(WAL_SCRUB_RETRY_DELAY_MS)
    }
    false
}
