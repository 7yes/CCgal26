package com.syes.mgalery.feature.grid

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.domain.policy.TimelineGroup
import com.syes.mgalery.domain.testing.mediaItem
import java.time.YearMonth
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Rows that land above the first visible one must not leave a grid resting at the top scrolled. */
@RunWith(RobolectricTestRunner::class)
class PhotoGridTopTest {

    @get:Rule
    val compose: ComposeContentTestRule = createComposeRule()

    private val library = (1L..20L).toList()
    private val month = TimelineGroup.Month(YearMonth.of(2026, 12))
    private val feed = MutableStateFlow(PagingData.from(timeline(older = library)))

    private fun timeline(newer: List<Long> = emptyList(), older: List<Long>): List<TimelineItem> =
        buildList {
            if (newer.isNotEmpty()) {
                add(TimelineItem.Header(TimelineGroup.Today, newer.first()))
                newer.forEach { add(TimelineItem.Photo(mediaItem(it))) }
            }
            add(TimelineItem.Header(month, older.first()))
            older.forEach { add(TimelineItem.Photo(mediaItem(it))) }
        }

    private fun show(): GridHolder {
        val holder = GridHolder()
        compose.setContent {
            val state = rememberLazyGridState()
            holder.state = state
            val items = feed.collectAsLazyPagingItems()
            PhotoGrid(
                items = items,
                columns = 2,
                onColumnsChange = {},
                onPhotoClick = {},
                modifier = Modifier.width(200.dp).height(200.dp),
                state = state,
            )
        }
        compose.waitForIdle()
        return holder
    }

    private class GridHolder {
        var state by mutableStateOf<androidx.compose.foundation.lazy.grid.LazyGridState?>(null)
    }

    @Test
    fun `newer rows prepended to a grid at the top stay in view`() {
        val grid = show()
        assertEquals(0, grid.state!!.firstVisibleItemIndex)

        feed.value = PagingData.from(timeline(newer = listOf(100L, 101L, 102L), older = library))
        compose.waitForIdle()

        assertEquals(0, grid.state!!.firstVisibleItemIndex)
        assertEquals(0, grid.state!!.firstVisibleItemScrollOffset)
    }

    @Test
    fun `a grid the user scrolled away from the top is left where it is`() {
        val grid = show()
        compose.runOnIdle { kotlinx.coroutines.runBlocking { grid.state!!.scrollToItem(3) } }
        compose.waitForIdle()
        val before = grid.state!!.firstVisibleItemIndex
        assertEquals(3, before)

        feed.value = PagingData.from(timeline(newer = listOf(100L, 101L, 102L), older = library))
        compose.waitForIdle()

        // Anchored on the same row (now 4 positions further down), not yanked to the top.
        assertEquals(before + 4, grid.state!!.firstVisibleItemIndex)
    }
}
