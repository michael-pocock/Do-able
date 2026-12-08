package com.michaelp.doable.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Hold and drag to reorder rows of a LazyColumn. The screen keeps its own row order while a
 * drag is going on (in [onMove]) and saves it in [onDrop].
 *
 * Rows that accept a drop ([canDropInto], such as a group header for a list) have a drop zone in
 * their middle half: held there, the row is marked as [intoKey] instead of being passed, and
 * letting go calls [onDropInto].
 */
class DragReorderState(
    private val listState: LazyListState,
    private val scope: CoroutineScope,
    private val haptics: HapticFeedback,
) {
    var draggingKey by mutableStateOf<Any?>(null)
        private set
    var offsetY by mutableFloatStateOf(0f)
        private set
    var offsetX by mutableFloatStateOf(0f)
        private set

    /** The row the dragged row would be dropped into, if it is held over one's drop zone. */
    var intoKey by mutableStateOf<Any?>(null)
        private set

    /** Whether the dragged row may take the place of the row with this key. */
    var canTarget: (dragged: Any, target: Any) -> Boolean = { _, _ -> true }

    /** Whether the dragged row may be dropped into the row with this key. */
    var canDropInto: (dragged: Any, target: Any) -> Boolean = { _, _ -> false }
    var onStart: (Any) -> Unit = {}
    var onMove: (from: Any, to: Any) -> Unit = { _, _ -> }
    var onDrop: (key: Any, dx: Float) -> Unit = { _, _ -> }
    var onDropInto: (key: Any, target: Any) -> Unit = { _, _ -> }

    /** Held and let go without moving: when set, called instead of [onDrop]. */
    var onHold: ((Any) -> Unit)? = null
    private var moved = false
    private var scroller: Job? = null

    fun start(key: Any) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        draggingKey = key
        offsetX = 0f
        offsetY = 0f
        intoKey = null
        moved = false
        onStart(key)
    }

    fun drag(dx: Float, dy: Float) {
        if (draggingKey == null) return
        offsetX += dx
        offsetY += dy
        if (kotlin.math.abs(offsetX) + kotlin.math.abs(offsetY) > HOLD_SLOP) moved = true
        update()
    }

    /** Finds the row under the dragged one: pass it, or mark it as the drop target; scrolls at the edges. */
    private fun update() {
        val key = draggingKey ?: return
        val info = listState.layoutInfo
        val current = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val top = current.offset + offsetY
        val center = top + current.size / 2f
        val under = info.visibleItemsInfo.firstOrNull { item ->
            item.key != key && center >= item.offset && center <= item.offset + item.size
        }
        var into: Any? = null
        if (under != null) {
            val fraction = (center - under.offset) / under.size
            val zone = canDropInto(key, under.key)
            val pass = when {
                !zone -> true
                // A drop zone is passed only once the row is past its middle half.
                under.index < current.index -> fraction < 0.25f
                else -> fraction > 0.75f
            }
            if (zone && fraction in 0.25f..0.75f) into = under.key
            if (pass && canTarget(key, under.key)) swap(current, under)
        }
        if (into != intoKey) {
            intoKey = into
            if (into != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        }
        autoScroll(top, current.size)
    }

    /** Keeps scrolling while the row is held near the top or bottom edge, even without moving the finger. */
    private fun autoScroll(top: Float, size: Int) {
        val info = listState.layoutInfo
        val edge = 120f
        val step = when {
            top < info.viewportStartOffset + edge -> -18f
            top + size > info.viewportEndOffset - edge -> 18f
            else -> 0f
        }
        if (step == 0f || scroller?.isActive == true) return
        scroller = scope.launch {
            while (isActive && draggingKey != null) {
                if (!(if (step < 0) listState.canScrollBackward else listState.canScrollForward)) break
                val scrolled = listState.scrollBy(step)
                offsetY += scrolled
                delay(16)
                val key = draggingKey ?: break
                val now = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: break
                val nowTop = now.offset + offsetY
                val stillAtEdge = if (step < 0) nowTop < info.viewportStartOffset + edge else nowTop + now.size > listState.layoutInfo.viewportEndOffset - edge
                if (!stillAtEdge) break
                update()
            }
        }
    }

    private fun swap(current: LazyListItemInfo, target: LazyListItemInfo) {
        // Where the dragged row will be laid out once it has moved past the target.
        val newOffset = if (target.index > current.index) target.offset + target.size - current.size else target.offset
        moved = true
        // A LazyColumn keeps its first visible row in place: if that row is one of the two,
        // the list would jump with the move. Hold the scroll position where it is instead.
        val first = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        onMove(current.key, target.key)
        if (current.index == first || target.index == first) {
            scope.launch { listState.scrollToItem(first, firstOffset) }
        }
        offsetY -= (newOffset - current.offset)
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    fun end() {
        val key = draggingKey ?: return
        val dx = offsetX
        val into = intoKey
        scroller?.cancel()
        scroller = null
        draggingKey = null
        intoKey = null
        offsetX = 0f
        offsetY = 0f
        val hold = onHold
        when {
            !moved && hold != null -> hold(key)
            into != null -> onDropInto(key, into)
            else -> onDrop(key, dx)
        }
    }

    private companion object {
        /** Movement in pixels under which a hold counts as a hold, not a drag. */
        const val HOLD_SLOP = 24f
    }
}

@Composable
fun rememberDragReorderState(listState: LazyListState): DragReorderState {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    return remember(listState) { DragReorderState(listState, scope, haptics) }
}

/** Hold the row to pick it up, then drag. Taps still reach the row's own click handler. */
fun Modifier.dragToReorder(state: DragReorderState, key: Any, enabled: Boolean = true): Modifier =
    if (!enabled) this else composed {
        val dragging = state.draggingKey == key
        // Keep the dragged row composed when it scrolls out of view, so the drag isn't lost.
        val pinnable = LocalPinnableContainer.current
        DisposableEffect(dragging, pinnable) {
            val handle = if (dragging) pinnable?.pin() else null
            onDispose { handle?.release() }
        }
        this
            .pointerInput(key) {
                try {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { state.start(key) },
                        onDrag = { change, amount ->
                            change.consume()
                            state.drag(amount.x, amount.y)
                        },
                        onDragEnd = { state.end() },
                        onDragCancel = { state.end() },
                    )
                } finally {
                    // The row left the screen anyway: never leave a drag hanging.
                    if (state.draggingKey == key) state.end()
                }
            }
            .then(
                if (dragging) {
                    Modifier.zIndex(1f).graphicsLayer {
                        translationY = state.offsetY
                        shadowElevation = 12f
                    }
                } else {
                    Modifier
                },
            )
    }
