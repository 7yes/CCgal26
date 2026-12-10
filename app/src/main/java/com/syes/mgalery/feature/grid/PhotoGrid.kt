package com.syes.mgalery.feature.grid

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import com.syes.mgalery.R
import com.syes.mgalery.core.image.thumbnailCacheKey
import com.syes.mgalery.core.paging.peekOrNull
import com.syes.mgalery.core.ui.sharedMediaElement
import com.syes.mgalery.designsystem.component.MediaThumbnailImage
import com.syes.mgalery.designsystem.component.ShimmerBox
import com.syes.mgalery.designsystem.component.rememberShimmerAlpha
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.policy.GridColumns
import com.syes.mgalery.domain.policy.TimelineGroup
import java.time.format.DateTimeFormatter

private val GUTTER = 2.dp
private const val PINCH_STEP = 1.3f
private val IdleShimmerAlpha: State<Float> = mutableFloatStateOf(0.45f)

/**
 * Timeline grid: square crops, 2 dp gutters, sticky date headers, shimmer cells for unloaded pages.
 * A two-finger pinch changes the column count one step per gesture; one-finger drags still scroll.
 */
@Composable
fun PhotoGrid(
    items: LazyPagingItems<TimelineItem>,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    onPhotoClick: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(),
) {
    val currentOnColumnsChange = rememberUpdatedState(onColumnsChange)
    // One shimmer animation for the whole grid, running only while a placeholder is on screen
    // (an infinite transition otherwise keeps waking the main thread on every frame).
    val placeholderVisible by remember(state, items) {
        derivedStateOf {
            state.layoutInfo.visibleItemsInfo.any { items.peekOrNull(it.index) == null }
        }
    }
    val shimmerAlpha = if (placeholderVisible) rememberShimmerAlpha() else IdleShimmerAlpha
    val openLabel = stringResource(R.string.action_open)
    val keyOf = items.itemKey { item ->
        when (item) {
            is TimelineItem.Header -> "header-${item.firstMediaId}"
            is TimelineItem.Photo -> item.media.id
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = modifier.pinchToChangeColumns(columns, currentOnColumnsChange),
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(GUTTER),
        verticalArrangement = Arrangement.spacedBy(GUTTER),
    ) {
        // One interval per header and per run of photos (not one per item): this builder re-runs
        // on every page load, and with placeholders itemCount is the whole library.
        val count = items.itemCount
        var start = 0
        while (start < count) {
            val first = items.peek(start)
            if (first is TimelineItem.Header) {
                val group = first.group
                stickyHeader(key = keyOf(start), contentType = "header") { DateHeader(group) }
                start++
                continue
            }
            var end = start + 1
            while (end < count && items.peek(end) !is TimelineItem.Header) end++
            val offset = start
            items(count = end - offset, key = {
                keyOf(offset + it)
            }, contentType = { "photo" }) { i ->
                // items[index] (not peek) tells Paging this position is visible.
                when (val item = items[offset + i]) {
                    is TimelineItem.Photo -> {
                        val photo = item.media
                        MediaThumbnailImage(
                            uri = photo.uri,
                            contentDescription = photo.name,
                            memoryCacheKey = thumbnailCacheKey(photo.id),
                            modifier = Modifier
                                .aspectRatio(1f)
                                .sharedMediaElement(photo.id)
                                .clickable(onClickLabel = openLabel) { onPhotoClick(photo) },
                        )
                    }

                    else -> ShimmerBox(alpha = shimmerAlpha, modifier = Modifier.aspectRatio(1f))
                }
            }
            start = end
        }
    }
}

@Composable
private fun DateHeader(group: TimelineGroup) {
    val locale = LocalConfiguration.current.locales[0]
    val label = when (group) {
        TimelineGroup.Today -> stringResource(R.string.timeline_today)

        TimelineGroup.Yesterday -> stringResource(R.string.timeline_yesterday)

        is TimelineGroup.Month -> remember(group, locale) {
            val pattern = DateFormat.getBestDateTimePattern(locale, "MMMMyyyy")
            group.month
                .format(DateTimeFormatter.ofPattern(pattern, locale))
                .replaceFirstChar { it.titlecase(locale) }
        }
    }
    Text(
        text = label,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

private fun Modifier.pinchToChangeColumns(columns: Int, onChange: State<(Int) -> Unit>): Modifier =
    pointerInput(columns) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var zoom = 1f
            do {
                // Initial pass: see two-finger moves before the grid turns them into a scroll.
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } < 2) continue
                zoom *= event.calculateZoom()
                event.changes.forEach { it.consume() }
                val target = GridColumns.clamp(
                    when {
                        // fingers apart: bigger cells
                        zoom > PINCH_STEP -> columns - 1

                        // fingers together: denser grid
                        zoom < 1f / PINCH_STEP -> columns + 1

                        else -> columns
                    },
                )
                if (target != columns) {
                    onChange.value(target)
                    break
                }
            } while (event.changes.any { it.pressed })
        }
    }
