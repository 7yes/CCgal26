package com.syes.mgalery.keys.reveal

import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealSelection
import com.syes.mgalery.domain.usecase.privacy.SetTagRevealed
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.keys.reveal.RevealContract.Intent
import com.syes.mgalery.keys.reveal.RevealContract.Row
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RevealViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val tags = FakeTagRepository()
    private val selection = FakeRevealSelectionRepository()

    private fun viewModel() = RevealViewModel(
        ObserveTags(tags),
        ObserveRevealSelection(selection, tags),
        SetTagRevealed(selection),
    )

    @Test
    fun `lists every private tag with its switch`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        tags.add("Beach")
        selection.state.value = setOf(ana.id)

        assertEquals(
            listOf(Row(ana, shown = true), Row(FakeTagRepository.PRIVATE_TAG, shown = false)),
            viewModel().state.value.rows,
        )
    }

    @Test
    fun `a switch edits the reveal selection`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.ShownChanged(ana.id, shown = true))
        assertEquals(setOf(ana.id), selection.state.value)
        assertTrue(viewModel.state.value.rows.first { it.tag == ana }.shown)

        viewModel.onIntent(Intent.ShownChanged(ana.id, shown = false))
        assertEquals(emptySet<Long>(), selection.state.value)
    }
}
