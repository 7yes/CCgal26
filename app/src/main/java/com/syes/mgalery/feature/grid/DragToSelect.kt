package com.syes.mgalery.feature.grid

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.round
import androidx.paging.compose.LazyPagingItems
import com.syes.mgalery.core.paging.peekOrNull
import kotlinx.coroutines.flow.collectLatest

/** The selection while dragging from grid index [anchor] to [current]: what was selected before plus every photo in between. */
internal fun dragSelection(
    base: Set<Long>,
    anchor: Int,
    current: Int,
    photoIdAt: (Int) -> Long?,
): Set<Long> {
    val range = if (anchor <= current) anchor..current else current..anchor
    return base + range.mapNotNull(photoIdAt)
}

/** Auto-scroll step in px per frame: negative in the top [edge] band, positive in the bottom one, faster closer to the edge. */
internal fun autoScrollStep(y: Float, viewportHeight: Float, edge: Float, maxStep: Float): Float =
    when {
        y < edge -> -maxStep * ((edge - y) / edge).coerceAtMost(1f)

        y > viewportHeight - edge ->
            maxStep *
                ((y - (viewportHeight - edge)) / edge).coerceAtMost(1f)

        else -> 0f
    }

internal fun Set<Long>.toggled(id: Long): Set<Long> = if (id in this) this - id else this + id

/**
 * One drag-to-select session, shared by the gesture and the auto-scroll loop. [indexAt] finds the
 * grid index under a position; with `photosOnly` it skips everything but photo cells (the pinned
 * date header sits on top of the photos scrolled under it).
 */
@Stable
internal class DragSelectState(
    private val indexAt: (position: Offset, photosOnly: Boolean) -> Int?,
) {
    /** Px per frame; 0 when the finger is away from the edges or nothing is being dragged. */
    var autoScrollStep by mutableFloatStateOf(0f)
        private set

    var photoIdAt: (Int) -> Long? = { null }
    var onSelectionChange: (Set<Long>) -> Unit = {}
    var onStep: () -> Unit = {}

    private var anchor = NONE
    private var current = NONE
    private var base: Set<Long> = emptySet()
    private var pointer: Offset? = null

    /** Starts on the photo under [position]; false when there is none (header, placeholder, gutter). */
    fun start(position: Offset, selection: Set<Long>): Boolean {
        val index = indexAt(position, false) ?: return false
        val id = photoIdAt(index) ?: return false
        anchor = index
        current = index
        base = selection
        pointer = position
        onSelectionChange(base + id)
        return true
    }

    fun drag(position: Offset, step: Float) {
        pointer = position
        autoScrollStep = step
        refresh()
    }

    /** Re-reads the photo under the finger; also called after each auto-scroll step (items move, the finger doesn't). */
    fun refresh() {
        val position = pointer ?: return
        // Photos only: over the pinned header, the header's lower index would extend the range to
        // the whole section above.
        val index = indexAt(position, true) ?: return
        if (index == current) return
        current = index
        onStep()
        onSelectionChange(dragSelection(base, anchor, index, photoIdAt))
    }

    fun end() {
        anchor = NONE
        current = NONE
        pointer = null
        autoScrollStep = 0f
    }

    private companion object {
        const val NONE = -1
    }
}

private fun LazyGridState.indexAt(position: Offset, photosOnly: Boolean): Int? {
    val point = position.round()
    return layoutInfo.visibleItemsInfo
        .firstOrNull { item ->
            (!photosOnly || item.contentType == PHOTO_CONTENT_TYPE) &&
                IntRect(item.offset, item.size).contains(point)
        }
        ?.index
}

/**
 * The [DragSelectState] for [gridState]: maps grid indices to the photos in [items], reports
 * changes to [onSelectionChange] with a haptic tick per step, and auto-scrolls the grid while the
 * finger holds near an edge. Pair it with [dragToSelect].
 */
@Composable
internal fun rememberDragSelectState(
    gridState: LazyGridState,
    items: LazyPagingItems<TimelineItem>,
    onSelectionChange: (Set<Long>) -> Unit,
): DragSelectState {
    val haptics = LocalHapticFeedback.current
    val dragState = remember(gridState) {
        DragSelectState { position, photosOnly -> gridState.indexAt(position, photosOnly) }
    }
    SideEffect {
        dragState.photoIdAt = { index ->
            (items.peekOrNull(index) as? TimelineItem.Photo)?.media?.id
        }
        dragState.onSelectionChange = onSelectionChange
        dragState.onStep = { haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
    }
    LaunchedEffect(dragState) {
        snapshotFlow { dragState.autoScrollStep != 0f }.collectLatest { scrolling ->
            if (!scrolling) return@collectLatest
            while (true) {
                withFrameNanos { }
                gridState.scrollBy(dragState.autoScrollStep)
                dragState.refresh()
            }
        }
    }
    return dragState
}

/**
 * Long press + drag selection for [PhotoGrid] (spec §6.3): a long press selects the photo under
 * the finger ([onStart] then runs, e.g. for haptics), dragging selects the range from it, and
 * holding within [edgePx] of the top or bottom auto-scrolls by up to [maxStepPx] per frame. While
 * the finger is down, its events are consumed in the Initial pass, before the grid and the cells
 * see them: the grid doesn't scroll and lifting the finger doesn't click.
 *
 * [selection] and [onStart] are captured by the running gesture loop (it restarts only when
 * [state], [edgePx] or [maxStepPx] change): [selection] must read the current selection.
 */
internal fun Modifier.dragToSelect(
    state: DragSelectState,
    edgePx: Float,
    maxStepPx: Float,
    selection: () -> Set<Long>,
    onStart: () -> Unit,
): Modifier = pointerInput(state, edgePx, maxStepPx) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        if (!state.start(longPress.position, selection())) return@awaitEachGesture
        onStart()
        // Until the finger really moves, jitter around the long press position selects nothing.
        var dragging = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == longPress.id } ?: break
                change.consume()
                if (!change.pressed) break
                if (!dragging) {
                    val moved = (change.position - longPress.position).getDistance()
                    dragging = moved > viewConfiguration.touchSlop
                    if (!dragging) continue
                }
                val step =
                    autoScrollStep(change.position.y, size.height.toFloat(), edgePx, maxStepPx)
                state.drag(change.position, step)
            }
        } finally {
            state.end()
        }
    }
}
