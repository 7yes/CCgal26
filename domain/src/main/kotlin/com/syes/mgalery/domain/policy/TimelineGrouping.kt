package com.syes.mgalery.domain.policy

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** The date header a timeline photo sits under. */
sealed interface TimelineGroup {
    data object Today : TimelineGroup
    data object Yesterday : TimelineGroup
    data class Month(val month: YearMonth) : TimelineGroup
}

object TimelineGrouping {
    fun groupOf(takenAt: Long, today: LocalDate, zone: ZoneId): TimelineGroup {
        val date = Instant.ofEpochMilli(takenAt).atZone(zone).toLocalDate()
        return when (date) {
            today -> TimelineGroup.Today
            today.minusDays(1) -> TimelineGroup.Yesterday
            else -> TimelineGroup.Month(YearMonth.from(date))
        }
    }
}
