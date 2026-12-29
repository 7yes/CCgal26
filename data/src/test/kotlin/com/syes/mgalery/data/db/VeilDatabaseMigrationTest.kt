package com.syes.mgalery.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.vaultItemEntity
import com.syes.mgalery.data.testing.vaultMediaEntity
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VeilDatabaseMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        context.deleteDatabase(NAME)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(NAME)
    }

    @Test
    fun `version 1 migrates to the latest keeping pictures and favorites`() = runTest {
        createDatabase(version = 1) {
            execSQL(insertMedia(id = 1))
            execSQL("INSERT INTO favorites (mediaId, addedAt) VALUES (1, 0)")
        }

        withLatest { db ->
            assertNotNull(db.mediaDao().get(1))
            assertTrue(db.mediaDao().isFavorite(1))
            db.mediaDao().upsert(listOf(mediaEntity(2, isTrashed = true)))
            db.trashDao().log(listOf(2), now = 1)
            assertEquals(listOf(2L), db.trashDao().loggedIds())
        }
    }

    @Test
    fun `version 1 migrates to the latest with the built-in Private tag`() = runTest {
        createDatabase(version = 1) { execSQL(insertMedia(id = 1)) }

        withLatest { db ->
            assertEquals(
                listOf(TagEntity(id = 1, name = "Private", isPrivate = true, isBuiltIn = true)),
                db.tagDao().tags(includeRegular = true, includePrivate = true).first(),
            )
        }
    }

    @Test
    fun `version 2 migrates to 3 with fingerprints and the logged trash expiry`() = runTest {
        createDatabase(version = 2) {
            execSQL(insertMedia(id = 1))
            execSQL(insertMedia(id = 2, isTrashed = true, dateExpires = 1_700))
            execSQL("INSERT INTO favorites (mediaId, addedAt) VALUES (1, 0)")
            execSQL("INSERT INTO trash_log (mediaId, trashedAt) VALUES (2, 5)")
        }

        withLatest { db ->
            assertEquals(
                mediaFingerprint(1_000, 4_000, 3_000),
                db.mediaDao().get(1)?.fingerprint,
            )
            assertTrue(db.mediaDao().isFavorite(1))
            // Auto-empty still trusts the entry: its expiry was copied from the picture.
            assertEquals(listOf(2L), db.trashDao().trashedByVeil().map { it.id })
        }
    }

    @Test
    fun `version 3 migrates to 4 with the built-in Private tag`() = runTest {
        createDatabase(version = 3) { execSQL(insertMedia(id = 1)) }

        withLatest { db ->
            val tagDao = db.tagDao()
            assertEquals(
                listOf(TagEntity(id = 1, name = "Private", isPrivate = true, isBuiltIn = true)),
                tagDao.tags(includeRegular = true, includePrivate = true).first(),
            )
            val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
            tagDao.assign(listOf(1), listOf(beach))
            assertEquals(
                listOf(beach),
                tagDao.tagsOf(1, includeRegular = true, includePrivate = true).first()
                    .map { it.id },
            )
        }
    }

    @Test
    fun `version 4 migrates to 5 with an empty carry-over table`() = runTest {
        createDatabase(version = 4) {
            execSQL(insertMedia(id = 1))
            execSQL("INSERT INTO tags (id, name, isPrivate, isBuiltIn) VALUES (1, 'Private', 1, 1)")
            execSQL("INSERT INTO media_tags (mediaId, tagId) VALUES (1, 1)")
        }

        withLatest { db ->
            val dao = db.mediaDao()
            assertEquals(emptyList<CarriedTagEntity>(), dao.carriedTags())
            assertEquals(
                listOf(1L),
                db.tagDao().tagsOf(1, includeRegular = true, includePrivate = true).first()
                    .map { it.id },
            )
            dao.dropKeepingTags(listOf(1))
            assertEquals(listOf(1L), dao.carriedTags().map { it.tagId })
        }
    }

    @Test
    fun `version 5 migrates to 6 keeping pictures as images with no duration`() = runTest {
        createDatabase(version = 5) {
            execSQL(insertMedia(id = 1))
            execSQL(insertMedia(id = 2))
            execSQL("INSERT INTO favorites (mediaId, addedAt) VALUES (1, 0)")
            execSQL("INSERT INTO tags (id, name, isPrivate, isBuiltIn) VALUES (1, 'Private', 1, 1)")
            execSQL("INSERT INTO media_tags (mediaId, tagId) VALUES (2, 1)")
        }

        withLatest { db ->
            val dao = db.mediaDao()
            for (id in listOf(1L, 2L)) {
                val row = dao.get(id)
                assertEquals(MEDIA_TYPE_IMAGE, row?.mediaType)
                assertNull(row?.durationMs)
            }
            assertTrue(dao.isFavorite(1))
            assertEquals(
                listOf(1L),
                db.tagDao().tagsOf(2, includeRegular = true, includePrivate = true).first()
                    .map { it.id },
            )
            dao.upsert(listOf(mediaEntity(3, mediaType = MEDIA_TYPE_VIDEO, durationMs = 4_000)))
            assertEquals(4_000L, dao.get(3)?.durationMs)
        }
    }

    @Test
    fun `version 6 migrates to 7 keeping rows as non-vault and adding empty vault tables`() =
        runTest {
            createDatabase(version = 6) {
                execSQL(insertMedia(id = 1))
                execSQL(insertMedia(id = 2))
                execSQL(insertMedia(id = 3, isTrashed = true, dateExpires = 9))
                execSQL(
                    "UPDATE media SET mediaType = 3, durationMs = 4000, " +
                        "uri = 'content://media/external_primary/video/media/2', " +
                        "mimeType = 'video/mp4' WHERE id = 2",
                )
                execSQL("INSERT INTO favorites (mediaId, addedAt) VALUES (1, 0)")
                execSQL(
                    "INSERT INTO tags (id, name, isPrivate, isBuiltIn) VALUES (1, 'Private', 1, 1)",
                )
                execSQL(
                    "INSERT INTO tags (id, name, isPrivate, isBuiltIn) VALUES (2, 'Beach', 0, 0)",
                )
                execSQL("INSERT INTO media_tags (mediaId, tagId) VALUES (2, 1)")
                execSQL("INSERT INTO media_tags (mediaId, tagId) VALUES (1, 2)")
                execSQL(
                    "INSERT INTO carried_tags (volumeName, fingerprint, tagId) VALUES ('v', 'fp', 1)",
                )
            }

            withLatest { db ->
                val dao = db.mediaDao()
                for (id in listOf(1L, 2L, 3L)) assertFalse(dao.get(id)!!.isVault)
                assertEquals(MEDIA_TYPE_VIDEO, dao.get(2)?.mediaType)
                assertEquals(4_000L, dao.get(2)?.durationMs)
                assertTrue(dao.isFavorite(1))
                assertEquals(
                    listOf(1L),
                    db.tagDao().tagsOf(2, includeRegular = true, includePrivate = true).first()
                        .map { it.id },
                )
                assertEquals(
                    listOf(2L),
                    db.tagDao().tagsOf(1, includeRegular = true, includePrivate = true).first()
                        .map { it.id },
                )
                assertEquals(listOf(1L), dao.carriedTags().map { it.tagId })
                assertEquals(emptyList<VaultJobEntity>(), db.vaultDao().jobs())
                assertEquals(0, db.vaultDao().countByState(VaultItemState.ENCRYPTED).first())
                assertEquals(emptySet<String>(), db.vaultDao().fileNames())
                val master = mutableSetOf<String>()
                db.openHelper.readableDatabase.query(
                    "SELECT name FROM sqlite_master WHERE name LIKE 'vault_%' OR name LIKE 'index_vault_%'",
                ).use { while (it.moveToNext()) master += it.getString(0) }
                assertEquals(
                    setOf(
                        "vault_item",
                        "vault_job",
                        "vault_sequence",
                        "index_vault_item_originalMediaId",
                        "index_vault_job_vaultId",
                    ),
                    master,
                )
                // The new tables accept rows.
                dao.upsert(listOf(vaultMediaEntity(-1)))
                db.vaultDao().insertItem(vaultItemEntity(-1))
                assertEquals(VaultItemState.ENCRYPTED, db.vaultDao().item(-1)?.state)
            }
        }

    @Test
    fun `version 7 migrates to 8 keeping vault items and defaulting the restore columns`() =
        runTest {
            createDatabase(version = 7) {
                execSQL(insertMedia(id = 1))
                execSQL(
                    "INSERT INTO media (id, volumeName, uri, name, dateTaken, dateAdded, " +
                        "sortKey, size, width, height, mimeType, bucketId, bucketName, " +
                        "relativePath, orientation, isTrashed, dateExpires, isAvailable, " +
                        "isVault) VALUES (-1, " +
                        "'vault', 'veil-vault://items/-1', 'Private photo', 1000, 1, 1000, 1000, " +
                        "4000, 3000, 'image/jpeg', 1, 'Camera', NULL, 0, 0, NULL, 1, 1)",
                )
                execSQL(
                    "INSERT INTO vault_item (mediaId, state, originalMediaId, originalUri, " +
                        "originalVolume, originalFingerprint, fileName, thumbName, metaBlob, " +
                        "createdAt, lastError) VALUES (-1, 'SECURED', NULL, NULL, NULL, NULL, " +
                        "'aa', 'bb', X'010203', 77, 'boom')",
                )
                execSQL(
                    "INSERT INTO media (id, volumeName, uri, name, dateTaken, dateAdded, " +
                        "sortKey, size, width, height, mimeType, bucketId, bucketName, " +
                        "relativePath, orientation, isTrashed, dateExpires, isAvailable, " +
                        "isVault) VALUES (-2, " +
                        "'vault', 'veil-vault://items/-2', 'Private photo', 1000, 1, 1000, 1000, " +
                        "4000, 3000, 'image/jpeg', 1, 'Camera', NULL, 0, 0, NULL, 1, 1)",
                )
                execSQL(
                    "INSERT INTO vault_item (mediaId, state, originalMediaId, originalUri, " +
                        "originalVolume, originalFingerprint, fileName, thumbName, metaBlob, " +
                        "createdAt, lastError) VALUES (-2, 'RESTORING', NULL, NULL, NULL, NULL, " +
                        "'cc', NULL, X'04', 78, NULL)",
                )
            }

            withLatest { db ->
                val dao = db.vaultDao()
                val kept = checkNotNull(dao.item(-1))
                assertEquals(VaultItemState.SECURED, kept.state)
                assertEquals("aa", kept.fileName)
                assertEquals("bb", kept.thumbName)
                assertEquals(listOf<Byte>(1, 2, 3), kept.metaBlob.toList())
                assertEquals(77L, kept.createdAt)
                assertEquals("boom", kept.lastError)
                assertNull(kept.restoreUri)
                assertEquals(0, kept.restoreAttempts)
                val restoring = checkNotNull(dao.item(-2))
                assertEquals(VaultItemState.RESTORING, restoring.state)
                assertNull(restoring.restoreUri)
                assertEquals(0, restoring.restoreAttempts)
                assertNotNull(db.mediaDao().get(1))
                // The new columns are writable.
                dao.setRestoreUri(-2, "content://media/x")
                dao.recordRestoreFailure(-2, "IO_ERROR")
                assertEquals(1, dao.item(-2)?.restoreAttempts)
                assertEquals("IO_ERROR", dao.item(-2)?.lastError)
                assertEquals("content://media/x", dao.item(-2)?.restoreUri)
            }
        }

    private suspend fun withLatest(block: suspend (VeilDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, VeilDatabase::class.java, NAME)
            .allowMainThreadQueries()
            .build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    /**
     * Creates the database exactly as exported in schemas/…/[version].json (what
     * `MigrationTestHelper` would do from assets, which local Robolectric tests don't get), then
     * runs [fill] on it.
     */
    private fun createDatabase(version: Int, fill: SQLiteDatabase.() -> Unit) {
        val file = context.getDatabasePath(NAME)
        file.parentFile?.mkdirs()
        // Unit tests run with the module directory as the working directory.
        val schema = JSONObject(File("$SCHEMAS/$version.json").readText())
            .getJSONObject("database")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace(TABLE_PLACEHOLDER, table))
                val indices = entity.optJSONArray("indices")
                if (indices != null) {
                    for (j in 0 until indices.length()) {
                        val createIndex = indices.getJSONObject(j).getString("createSql")
                        db.execSQL(createIndex.replace(TABLE_PLACEHOLDER, table))
                    }
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.fill()
            db.version = version
        }
    }

    /** A `media` row valid in every schema version (later columns have defaults). */
    private fun insertMedia(id: Long, isTrashed: Boolean = false, dateExpires: Long? = null) =
        "INSERT INTO media (id, volumeName, uri, name, dateTaken, dateAdded, sortKey, size, " +
            "width, height, mimeType, bucketId, bucketName, relativePath, orientation, " +
            "isTrashed, dateExpires, isAvailable) VALUES ($id, 'external_primary', " +
            "'content://media/external_primary/images/media/$id', 'IMG_$id.jpg', 1000, 1, " +
            "1000, 1000, 4000, 3000, 'image/jpeg', 1, 'Camera', 'DCIM/Camera/', 0, " +
            "${if (isTrashed) 1 else 0}, ${dateExpires ?: "NULL"}, 1)"

    private companion object {
        const val NAME = "migration-test.db"
        const val SCHEMAS = "schemas/com.syes.mgalery.data.db.VeilDatabase"
        const val TABLE_PLACEHOLDER = "\${TABLE_NAME}"
    }
}
