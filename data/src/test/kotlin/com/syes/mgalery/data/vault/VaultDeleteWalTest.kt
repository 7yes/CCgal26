package com.syes.mgalery.data.vault

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.domain.model.VaultDeleteOutcome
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

/**
 * Deleting a vault item must not leave its index row (folder, date, fingerprint) in the
 * write-ahead log: the delete truncates it afterwards, like the originals' deletion does.
 */
@RunWith(RobolectricTestRunner::class)
class VaultDeleteWalTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: VeilDatabase
    private val walFile get() = File(context.getDatabasePath(NAME).path + "-wal")

    @Before
    fun setUp() {
        db = VeilDatabase.builder(context, NAME).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun logHolds(marker: String): Boolean =
        walFile.exists() && String(walFile.readBytes(), Charsets.ISO_8859_1).contains(marker)

    @Test
    fun `a delete truncates the log so the deleted row's folder is not left behind`() = runTest {
        val h = MoverHarness(tmp.root, db)
        val repository = RoomVaultRepository(
            h.dao,
            h.storage,
            FakeVaultMoveScheduler(),
            h.originals,
            VaultGate { true },
            ShareGrantStore(),
        )
        val vaultId = h.givenSecured(1, randomBytes(5_000, 1))
        db.openHelper.writableDatabase.execSQL(
            "UPDATE media SET bucketName = '$MARKER' WHERE id = $vaultId",
        )
        assertTrue("the log holds the marker before the delete", logHolds(MARKER))

        val outcome = repository.deleteItems(listOf(vaultId))

        assertEquals(VaultDeleteOutcome(deleted = 1), outcome)
        assertFalse("the log still holds the deleted row", logHolds(MARKER))
        assertEquals(0L, walFile.length())
    }

    private companion object {
        const val NAME = "veil_delete_wal_test.db"
        const val MARKER = "SECRET_FOLDER_MARKER_7731"
    }
}
