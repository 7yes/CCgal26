package com.syes.mgalery.feature.grid

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DragToSelectTest {

    // Index 0 is a header; photos 10, 11, 12 sit at indices 1..3; index 4 is a placeholder.
    private val ids = mapOf(1 to 10L, 2 to 11L, 3 to 12L)
    private val photoIdAt: (Int) -> Long? = { ids[it] }

    // A one-column grid of 100 px rows scrolled by [scrolled] px, the date header (index 0) pinned
    // over the top row: only a photos-only lookup sees the photo scrolled under it.
    private var scrolled = 0f
    private val changes = mutableListOf<Set<Long>>()
    private val dragState = DragSelectState { position, photosOnly ->
        if (position.y < ROW) {
            if (photosOnly) null else 0
        } else {
            ((position.y + scrolled) / ROW).toInt().takeIf { it in 0..4 }
        }
    }.apply {
        photoIdAt = { ids[it] }
        onSelectionChange = { changes += it }
    }

    private fun at(index: Int) = Offset(50f, index * ROW + ROW / 2)

    @Test
    fun `dragging down selects the range and keeps the earlier selection`() {
        assertEquals(
            setOf(99L, 10L, 11L, 12L),
            dragSelection(setOf(99L), anchor = 1, current = 4, photoIdAt = photoIdAt),
        )
    }

    @Test
    fun `dragging back up shrinks the range to the anchor`() {
        assertEquals(setOf(11L, 12L), dragSelection(emptySet(), anchor = 3, current = 2, photoIdAt))
        assertEquals(setOf(12L), dragSelection(emptySet(), anchor = 3, current = 3, photoIdAt))
    }

    @Test
    fun `headers and placeholders are skipped`() {
        assertEquals(setOf(10L), dragSelection(emptySet(), anchor = 1, current = 0, photoIdAt))
    }

    @Test
    fun `auto-scroll speeds up towards the edges and stops in the middle`() {
        val step = { y: Float ->
            autoScrollStep(y, viewportHeight = 1_000f, edge = 100f, maxStep = 20f)
        }

        assertEquals(0f, step(500f), 0f)
        assertEquals(-20f, step(0f), 0f)
        assertEquals(-20f, step(-50f), 0f) // above the grid: capped
        assertEquals(10f, step(950f), 0f)
        assertEquals(20f, step(1_200f), 0f) // below the grid: capped
    }

    @Test
    fun `toggling adds and removes one id`() {
        assertEquals(setOf(1L, 2L), setOf(1L).toggled(2L))
        assertEquals(setOf(1L), setOf(1L, 2L).toggled(2L))
    }

    @Test
    fun `a long press on a header doesn't start selecting`() {
        assertFalse(dragState.start(at(0), emptySet()))
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `a long press then a drag across photos selects the range`() {
        assertTrue(dragState.start(at(1), setOf(99L)))
        assertEquals(setOf(99L, 10L), changes.last())

        dragState.drag(at(3), step = 0f)

        assertEquals(setOf(99L, 10L, 11L, 12L), changes.last())
    }

    @Test
    fun `dragging over the pinned header doesn't select the whole section`() {
        dragState.start(at(3), emptySet())

        dragState.drag(at(0), step = 0f)

        assertEquals(listOf(setOf(12L)), changes)
    }

    @Test
    fun `once the drag ended, a refresh changes nothing`() {
        dragState.start(at(1), emptySet())
        dragState.drag(at(2), step = 5f)
        dragState.end()
        scrolled = ROW // the photo under the old finger position changed

        dragState.refresh()

        assertEquals(listOf(setOf(10L), setOf(10L, 11L)), changes)
        assertEquals(0f, dragState.autoScrollStep, 0f)
    }

    private companion object {
        const val ROW = 100f
    }
}
