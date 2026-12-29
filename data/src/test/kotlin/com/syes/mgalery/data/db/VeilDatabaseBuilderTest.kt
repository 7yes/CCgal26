package com.syes.mgalery.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The one builder production and the plaintext audits share. */
@RunWith(RobolectricTestRunner::class)
class VeilDatabaseBuilderTest {
    private lateinit var db: VeilDatabase

    @Before
    fun setUp() {
        db =
            VeilDatabase.builder(ApplicationProvider.getApplicationContext<Context>(), "builder.db")
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() = db.close()

    // Inside a transaction the query runs on the primary connection, the one that deletes rows
    // (the setting is per connection).
    private fun pragma(name: String): Int = db.runInTransaction<Int> {
        db.openHelper.writableDatabase.query("PRAGMA $name").use {
            it.moveToFirst()
            it.getInt(0)
        }
    }

    @Test
    fun `secure_delete is on for the production-built database`() {
        assertEquals(1, pragma("secure_delete"))
    }

    @Test
    fun `the built-in Private tag is seeded`() {
        val private = db.openHelper.writableDatabase
            .query("SELECT isPrivate, isBuiltIn FROM tags WHERE id = 1").use {
                it.moveToFirst()
                it.getInt(0) to it.getInt(1)
            }
        assertEquals(1 to 1, private)
    }
}
