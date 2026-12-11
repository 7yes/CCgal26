package com.syes.mgalery.data.privacy

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreRevealSelectionRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `nothing is selected by default`() = runTest {
        assertEquals(emptySet<Long>(), repository().selection.first())
    }

    @Test
    fun `turning tags on and off updates the stored selection`() = runTest {
        val repository = repository()
        repository.setRevealed(2, revealed = true)
        repository.setRevealed(3, revealed = true)
        repository.setRevealed(2, revealed = false)
        repository.setRevealed(4, revealed = false)

        assertEquals(setOf(3L), repository.selection.first())
    }

    private fun TestScope.repository() = DataStoreRevealSelectionRepository(
        PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "reveal.preferences_pb") },
        ),
    )
}
