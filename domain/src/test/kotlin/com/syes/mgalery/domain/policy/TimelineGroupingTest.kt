package com.syes.mgalery.domain.policy

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineGroupingTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 9)

    private fun at(date: LocalDate, hour: Int = 12): Long =
        date.atTime(hour, 0).atZone(utc).toInstant().toEpochMilli()

    @Test
    fun `same day is Today`() {
        assertEquals(TimelineGroup.Today, TimelineGrouping.groupOf(at(today, 0), today, utc))
    }

    @Test
    fun `previous day is Yesterday`() {
        assertEquals(
            TimelineGroup.Yesterday,
            TimelineGrouping.groupOf(at(today.minusDays(1), 23), today, utc),
        )
    }

    @Test
    fun `older days group by month`() {
        assertEquals(
            TimelineGroup.Month(YearMonth.of(2026, 12)),
            TimelineGrouping.groupOf(at(LocalDate.of(2026, 12, 2)), today, utc),
        )
        assertEquals(
            TimelineGroup.Month(YearMonth.of(2025, 1)),
            TimelineGrouping.groupOf(at(LocalDate.of(2025, 1, 31)), today, utc),
        )
    }

    @Test
    fun `future dates count as Today`() {
        assertEquals(
            TimelineGroup.Today,
            TimelineGrouping.groupOf(at(today.plusDays(3)), today, utc),
        )
        assertEquals(
            TimelineGroup.Today,
            TimelineGrouping.groupOf(at(LocalDate.of(2027, 5, 1)), today, utc),
        )
    }

    @Test
    fun `uses the given zone`() {
        // 2026-12-09T02:00Z is still December 8 in New York.
        val newYork = ZoneId.of("America/New_York")
        assertEquals(
            TimelineGroup.Yesterday,
            TimelineGrouping.groupOf(at(today, 2), today, newYork),
        )
    }
}
