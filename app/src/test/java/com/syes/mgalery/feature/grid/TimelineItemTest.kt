package com.syes.mgalery.feature.grid

import androidx.paging.PagingData
import androidx.paging.testing.asSnapshot
import com.syes.mgalery.domain.policy.TimelineGroup
import com.syes.mgalery.domain.testing.mediaItem
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineItemTest {

    private val today = LocalDate.of(2026, 12, 9)

    private fun at(date: LocalDate): Long =
        date.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test
    fun `a header precedes each new date group`() = runTest {
        val photos = listOf(
            mediaItem(1, takenAt = at(today)),
            mediaItem(2, takenAt = at(today)),
            mediaItem(3, takenAt = at(today.minusDays(1))),
            mediaItem(4, takenAt = at(LocalDate.of(2026, 11, 3))),
        )

        val items = flowOf(PagingData.from(photos))
            .map { it.withDateHeaders(today, ZoneOffset.UTC) }
            .asSnapshot()

        assertEquals(
            listOf(
                TimelineItem.Header(TimelineGroup.Today, 1),
                TimelineItem.Photo(photos[0]),
                TimelineItem.Photo(photos[1]),
                TimelineItem.Header(TimelineGroup.Yesterday, 3),
                TimelineItem.Photo(photos[2]),
                TimelineItem.Header(TimelineGroup.Month(YearMonth.of(2026, 11)), 4),
                TimelineItem.Photo(photos[3]),
            ),
            items,
        )
    }

    @Test
    fun `a future-dated first photo gets the Today header and no other`() = runTest {
        val photos = listOf(
            mediaItem(1, takenAt = at(today.plusDays(2))),
            mediaItem(2, takenAt = at(today)),
            mediaItem(3, takenAt = at(today.minusDays(1))),
        )

        val items = flowOf(PagingData.from(photos))
            .map { it.withDateHeaders(today, ZoneOffset.UTC) }
            .asSnapshot()

        assertEquals(
            listOf(
                TimelineItem.Header(TimelineGroup.Today, 1),
                TimelineItem.Photo(photos[0]),
                TimelineItem.Photo(photos[1]),
                TimelineItem.Header(TimelineGroup.Yesterday, 3),
                TimelineItem.Photo(photos[2]),
            ),
            items,
        )
    }
}
