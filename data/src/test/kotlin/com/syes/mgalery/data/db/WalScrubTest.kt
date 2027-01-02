package com.syes.mgalery.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.vault.RoomVaultSweeper
import com.syes.mgalery.data.vault.VaultStorage
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WalScrubTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: VeilDatabase
    private val dbFile get() = context.getDatabasePath(NAME)
    private val walFile get() = File(dbFile.path + "-wal")

    @Before
    fun setUp() {
        db = VeilDatabase.builder(context, NAME).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    // --- the retry loop (no database)

    @Test
    fun `a busy log is retried until it truncates`() = runTest {
        val answers = ArrayDeque(listOf(1, 1, 0))
        var calls = 0

        val done = checkpointUntilTruncated {
            calls++
            answers.removeFirst()
        }

        assertTrue(done)
        assertEquals(3, calls)
    }

    @Test
    fun `a log that stays busy gives up after the bounded attempts without throwing`() = runTest {
        var calls = 0

        val done = checkpointUntilTruncated {
            calls++
            1
        }

        assertFalse(done)
        assertEquals(WAL_SCRUB_ATTEMPTS, calls)
    }

    @Test
    fun `a failing checkpoint is not an error`() = runTest {
        assertFalse(checkpointUntilTruncated { error("database closed") })
    }

    // --- the real database

    private suspend fun leaveNamesInTheLog() {
        db.mediaDao().upsert((1L..50L).map { mediaEntity(it).copy(name = "SECRET_NAME_$it.jpg") })
        db.openHelper.writableDatabase.execSQL("DELETE FROM media")
        assertTrue("the log holds the deleted rows", walFile.length() > 0)
    }

    @Test
    fun `scrubWal truncates a log nobody is reading`() = runTest {
        leaveNamesInTheLog()

        assertTrue(db.vaultDao().scrubWal())

        assertEquals(0L, walFile.length())
    }

    @Test
    fun `a reader holding the log makes scrubWal answer false and a later run succeeds`() =
        runTest {
            leaveNamesInTheLog()
            // A second connection that keeps a read snapshot open, like a Paging or Flow query.
            val reader = SQLiteDatabase.openDatabase(
                dbFile.path,
                null,
                SQLiteDatabase.OPEN_READONLY,
            )
            reader.beginTransactionReadOnly()
            reader.rawQuery("SELECT COUNT(*) FROM media", null).use { it.moveToFirst() }
            db.mediaDao().upsert(listOf(mediaEntity(900).copy(name = "SECRET_NAME_900.jpg")))

            assertFalse("busy: nothing may be reported as done", db.vaultDao().scrubWal())
            assertTrue(walFile.length() > 0)

            reader.endTransaction()
            reader.close()

            assertTrue(db.vaultDao().scrubWal())
            assertEquals(0L, walFile.length())
        }

    @Test
    fun `the sweeper retries the checkpoint at every pass`() = runTest {
        leaveNamesInTheLog()
        val sweeper = RoomVaultSweeper(
            db.vaultDao(),
            VaultStorage(File(tmp.root, "vault"), usableSpace = { Long.MAX_VALUE }),
        )

        sweeper.sweepQuietly()

        assertEquals(0L, walFile.length())
    }

    private companion object {
        const val NAME = "walscrub.db"
    }
}
