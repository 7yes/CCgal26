package com.syes.mgalery.data.trash

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreAutoEmptyRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `stores and clears when the app left`() = runTest {
        val repository = repository()
        assertNull(repository.leftAt())

        repository.setLeftAt(1_234)
        assertEquals(1_234L, repository.leftAt())

        repository.clearLeftAt()
        assertNull(repository.leftAt())
    }

    private fun TestScope.repository() = DataStoreAutoEmptyRepository(
        PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "auto_empty.preferences_pb") },
        ),
    )
}
