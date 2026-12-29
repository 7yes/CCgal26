package com.syes.mgalery.feature.grid

import android.text.format.DateFormat
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import com.syes.mgalery.R
import com.syes.mgalery.core.image.thumbnailCacheKey
import com.syes.mgalery.core.paging.peekOrNull
import com.syes.mgalery.core.privacy.LocalHidePrivate
import com.syes.mgalery.core.privacy.isPrivate
import com.syes.mgalery.core.ui.sharedMediaElement
import com.syes.mgalery.designsystem.component.MediaThumbnailImage
import com.syes.mgalery.designsystem.component.ShimmerBox
import com.syes.mgalery.designsystem.component.rememberShimmerAlpha
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.policy.GridColumns
import com.syes.mgalery.domain.policy.TimelineGroup
import java.time.format.DateTimeFormatter

/** The content type of photo cells; drag-to-select hit-tests only these. */
internal const val PHOTO_CONTENT_TYPE = "photo"

private val GUTTER = 2.dp
private const val PINCH_STEP = 1.3f
private const val SELECTED_SCALE = 0.85f
private val IdleShimmerAlpha: State<Float> = mutableFloatStateOf(0.45f)
private val AUTO_SCROLL_EDGE = 64.dp
private val AUTO_SCROLL_MAX_STEP = 16.dp

/**
 * Timeline grid: square crops, 2 dp gutters, sticky date headers, shimmer cells for unloaded pages.
 * A two-finger pinch changes the column count one step per gesture; one-finger drags still scroll.
 * With [onSelectionChange], a long press starts selecting and a drag extends it (spec §6.3); taps
 * always go to [onPhotoClick] (the caller decides between opening and toggling). With
 * [tapSelects], a tap selects even outside selection mode (TalkBack says so).
 */
@Composable
fun PhotoGrid(
    items: LazyPagingItems<TimelineItem>,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    onPhotoClick: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    selection: Set<Long> = emptySet(),
    onSelectionChange: ((Set<Long>) -> Unit)? = null,
    tapSelects: Boolean = false,
    state: LazyGridState = rememberLazyGridState(),
) {
    val currentOnColumnsChange = rememberUpdatedState(onColumnsChange)
    // Read only inside cells and click handlers: the grid builder below doesn't capture them, so a
    // selection change recomposes the visible cells without re-running it over every item.
    val currentSelection = rememberUpdatedState(selection)
    val currentOnSelectionChange = rememberUpdatedState(onSelectionChange)
    val currentOnPhotoClick = rememberUpdatedState(onPhotoClick)
    val selectable = onSelectionChange != null
    // One shimmer animation for the whole grid, running only while a placeholder is on screen
    // (an infinite transition otherwise keeps waking the main thread on every frame).
    val placeholderVisible by remember(state, items) {
        derivedStateOf {
            state.layoutInfo.visibleItemsInfo.any { items.peekOrNull(it.index) == null }
        }
    }
    val shimmerAlpha = if (placeholderVisible) rememberShimmerAlpha() else IdleShimmerAlpha
    val openLabel = stringResource(R.string.action_open)
    val selectLabel = stringResource(R.string.action_select)
    val deselectLabel = stringResource(R.string.action_deselect)
    val selectModifier = if (onSelectionChange != null) {
        val dragState = rememberDragSelectState(state, items, onSelectionChange)
        val density = LocalDensity.current
        val haptics = LocalHapticFeedback.current
        Modifier.dragToSelect(
            state = dragState,
            edgePx = with(density) { AUTO_SCROLL_EDGE.toPx() },
            maxStepPx = with(density) { AUTO_SCROLL_MAX_STEP.toPx() },
            selection = { currentSelection.value },
            onStart = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
        )
    } else {
        Modifier
    }
    val keyOf = remember(items) {
        items.itemKey { item ->
            when (item) {
                is TimelineItem.Header -> "header-${item.firstMediaId}"
                is TimelineItem.Photo -> item.media.id
            }
        }
    }
    KeepTopInView(items, keyOf, state)
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = modifier
            .pinchToChangeColumns(columns, currentOnColumnsChange)
            .then(selectModifier),
        state = state,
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
            }, contentType = { PHOTO_CONTENT_TYPE }) { i ->
                // items[index] (not peek) tells Paging this position is visible.
                when (val item = items[offset + i]) {
                    is TimelineItem.Photo -> {
                        val photo = item.media
                        val selecting = currentSelection.value.isNotEmpty()
                        val selected = photo.id in currentSelection.value
                        PhotoCell(
                            photo = photo,
                            selecting = selecting,
                            selected = selected,
                            clickLabel = when {
                                !selecting && !tapSelects -> openLabel
                                selected -> deselectLabel
                                else -> selectLabel
                            },
                            selectLabel = selectLabel,
                            onClick = { currentOnPhotoClick.value(photo) },
                            // TalkBack's long-press action; a touch long press is handled by the grid.
                            onSelect = if (selectable && !selecting) {
                                {
                                    currentOnSelectionChange.value?.invoke(
                                        currentSelection.value + photo.id,
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }

                    else -> ShimmerBox(alpha = shimmerAlpha, modifier = Modifier.aspectRatio(1f))
                }
            }
            start = end
        }
    }
}

/**
 * Rows that arrive above the first one (a sync that makes hidden videos available, a new photo)
 * must show when the user is looking at the top. A lazy grid keeps the item it shows in place, so
 * without this the new rows would sit just above the viewport. A grid scrolled away from the top
 * is left where it is.
 */
@Composable
private fun KeepTopInView(
    items: LazyPagingItems<TimelineItem>,
    keyOf: (Int) -> Any,
    state: LazyGridState,
) {
    // The key of the first row the last time this ran; while the user rests at the top it is the
    // row the grid keeps in place.
    var lastTopKey by remember(items) { mutableStateOf<Any?>(null) }
    // Read here so a change of the first row recomposes this.
    val key = if (items.itemCount > 0 && items.peek(0) != null) keyOf(0) else null
    SideEffect {
        if (key == null) return@SideEffect
        // The grid is still showing the old first row (its layout may not have run with the new
        // rows yet, or already has and followed that row down): it would keep it in place.
        val shown = state.layoutInfo.visibleItemsInfo
            .firstOrNull { it.index == state.firstVisibleItemIndex }?.key
        if (lastTopKey != null && shown == lastTopKey && key != lastTopKey) {
            state.requestScrollToItem(0)
        }
        lastTopKey = key
    }
}

/** A square photo; while selecting it shows a check mark and shrinks to 0.85 when selected (spec §6.4). */
@Composable
private fun PhotoCell(
    photo: MediaItem,
    selecting: Boolean,
    selected: Boolean,
    clickLabel: String,
    selectLabel: String,
    onClick: () -> Unit,
    onSelect: (() -> Unit)?,
) {
    // A locked Veil never draws a private photo, even from a page loaded before the lock.
    if (photo.isPrivate && LocalHidePrivate.current) {
        Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant))
        return
    }
    val scale by animateFloatAsState(
        targetValue = if (selected) SELECTED_SCALE else 1f,
        label = "selectedScale",
    )
    Box(
        Modifier
            .aspectRatio(1f)
            .semantics {
                if (selecting) this.selected = selected
                if (onSelect != null) {
                    onLongClick(label = selectLabel) {
                        onSelect()
                        true
                    }
                }
            }
            .clickable(onClickLabel = clickLabel, onClick = onClick),
    ) {
        MediaThumbnailImage(
            uri = photo.uri,
            contentDescription = photo.name,
            memoryCacheKey = thumbnailCacheKey(photo.id),
            modifier = Modifier
                .fillMaxSize()
                .sharedMediaElement(photo.id)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
        )
        if (selecting) {
            SelectionMark(selected, Modifier.align(Alignment.TopStart).padding(6.dp))
        }
        // A vault item is private even if its tags are momentarily gone (see MediaItem.isPrivate).
        if (photo.isPrivate) {
            PrivateBadge(Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        if (photo.type == MediaType.Video) {
            VideoBadge(photo.durationMs, Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
    }
}

@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Crossfade(targetState = selected, modifier = modifier, label = "selectionMark") { isSelected ->
        if (isSelected) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(24.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape),
            )
        } else {
            Icon(
                Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null,
                tint = Color.White,
                // A faint scrim keeps the white ring visible on bright photos.
                modifier = Modifier
                    .size(24.dp)
                    .background(Color.Black.copy(alpha = 0.25f), CircleShape),
            )
        }
    }
}

/** Spec §3.4: a small lock on revealed private photos (read by TalkBack with the photo's name). */
@Composable
private fun PrivateBadge(modifier: Modifier = Modifier) {
    Icon(
        Icons.Filled.Lock,
        contentDescription = stringResource(R.string.private_badge),
        tint = Color.White,
        modifier = modifier
            .size(20.dp)
            .background(Color.Black.copy(alpha = 0.35f), CircleShape)
            .padding(3.dp),
    )
}

/** A play glyph and the duration (just the glyph without one) on a scrim that reads on any photo. */
@Composable
private fun VideoBadge(durationMs: Long?, modifier: Modifier = Modifier) {
    val label = durationLabel(durationMs)
    val description = if (label == null) {
        stringResource(R.string.video_badge)
    } else {
        stringResource(R.string.video_badge_duration, label)
    }
    Row(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.PlayArrow,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(16.dp),
        )
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.padding(start = 2.dp, end = 4.dp),
            )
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
