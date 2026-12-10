package com.syes.mgalery.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.testing.mediaEntity
import java.io.File
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    fun `version 1 migrates to 2 keeping pictures and favorites`() = runTest {
        createVersion1()

        val db = Room.databaseBuilder(context, VeilDatabase::class.java, NAME)
            .allowMainThreadQueries()
            .build()
        try {
            assertNotNull(db.mediaDao().get(1))
            assertTrue(db.mediaDao().isFavorite(1))
            db.mediaDao().upsert(listOf(mediaEntity(2, isTrashed = true)))
            db.trashDao().log(listOf(2), now = 1)
            assertEquals(listOf(2L), db.trashDao().loggedIds())
        } finally {
            db.close()
        }
    }

    /** Creates the database exactly as exported in schemas/…/1.json, with one favorite picture. */
    private fun createVersion1() {
        val file = context.getDatabasePath(NAME)
        file.parentFile?.mkdirs()
        // Unit tests run with the module directory as the working directory.
        val schema = JSONObject(File(SCHEMA_V1).readText()).getJSONObject("database")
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
            db.execSQL(
                "INSERT INTO media (id, volumeName, uri, name, dateTaken, dateAdded, " +
                    "sortKey, size, width, height, mimeType, bucketId, bucketName, " +
                    "relativePath, orientation, isTrashed, dateExpires, isAvailable) " +
                    "VALUES (1, 'external_primary', " +
                    "'content://media/external_primary/images/media/1', 'IMG_1.jpg', " +
                    "1000, 1, 1000, 1000, 4000, 3000, 'image/jpeg', 1, 'Camera', " +
                    "'DCIM/Camera/', 0, 0, NULL, 1)",
            )
            db.execSQL("INSERT INTO favorites (mediaId, addedAt) VALUES (1, 0)")
            db.version = 1
        }
    }

    private companion object {
        const val NAME = "migration-test.db"
        const val SCHEMA_V1 = "schemas/com.syes.mgalery.data.db.VeilDatabase/1.json"
        const val TABLE_PLACEHOLDER = "\${TABLE_NAME}"
    }
}
