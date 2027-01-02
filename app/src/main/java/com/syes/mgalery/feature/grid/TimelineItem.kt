package com.syes.mgalery.feature.grid

import androidx.paging.PagingData
import androidx.paging.insertSeparators
import androidx.paging.map
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.policy.TimelineGroup
import com.syes.mgalery.domain.policy.TimelineGrouping
import java.time.LocalDate
import java.time.ZoneId

sealed interface TimelineItem {
    /** Keyed by the first photo under it ([firstMediaId]), which is unique across the list. */
    data class Header(val group: TimelineGroup, val firstMediaId: Long) : TimelineItem
    data class Photo(val media: MediaItem) : TimelineItem
}

/** Interleaves Today / Yesterday / Month headers into a newest-first photo stream. */
fun PagingData<MediaItem>.withDateHeaders(
    today: LocalDate,
    zone: ZoneId,
): PagingData<TimelineItem> = map { TimelineItem.Photo(it) }
    .insertSeparators<TimelineItem.Photo, TimelineItem> { before, after ->
        if (after == null) return@insertSeparators null
        val group = TimelineGrouping.groupOf(after.media.takenAt, today, zone)
        val previous = before?.let { TimelineGrouping.groupOf(it.media.takenAt, today, zone) }
        if (group != previous) TimelineItem.Header(group, after.media.id) else null
    }

/** Photos only, for grids without date headers (the Recycle bin). */
fun PagingData<MediaItem>.withoutHeaders(): PagingData<TimelineItem> = map {
    TimelineItem.Photo(it)
}
