package com.michaelp.doable.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Hold and drag to reorder rows of a LazyColumn. The screen keeps its own row order while a
 * drag is going on (in [onMove]) and saves it in [onDrop].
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

    /** Whether the dragged row may take the place of the row with this key. */
    var canTarget: (dragged: Any, target: Any) -> Boolean = { _, _ -> true }
    var onStart: (Any) -> Unit = {}
    var onMove: (from: Any, to: Any) -> Unit = { _, _ -> }
    var onDrop: (key: Any, dx: Float) -> Unit = { _, _ -> }

    /** Held and let go without moving: when set, called instead of [onDrop]. */
    var onHold: ((Any) -> Unit)? = null
    private var moved = false

    fun start(key: Any) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        draggingKey = key
        offsetX = 0f
        offsetY = 0f
        moved = false
        onStart(key)
    }

    fun drag(dx: Float, dy: Float) {
        val key = draggingKey ?: return
        offsetX += dx
        offsetY += dy
        if (kotlin.math.abs(offsetX) + kotlin.math.abs(offsetY) > HOLD_SLOP) moved = true
        val info = listState.layoutInfo
        val current = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val top = current.offset + offsetY
        val center = top + current.size / 2f
        val target = info.visibleItemsInfo.firstOrNull { item ->
            item.key != key && center >= item.offset && center <= item.offset + item.size && canTarget(key, item.key)
        }
        if (target != null) swap(current, target)

        // Scroll when the row is held near the top or bottom edge.
        val edge = 120f
        val step = when {
            top < info.viewportStartOffset + edge -> -24f
            top + current.size > info.viewportEndOffset - edge -> 24f
            else -> 0f
        }
        if (step != 0f && (if (step < 0) listState.canScrollBackward else listState.canScrollForward)) {
            scope.launch {
                val scrolled = listState.scrollBy(step)
                offsetY += scrolled
            }
        }
    }

    private fun swap(current: LazyListItemInfo, target: LazyListItemInfo) {
        // Where the dragged row will be laid out once it has moved past the target.
        val newOffset = if (target.index > current.index) target.offset + target.size - current.size else target.offset
        moved = true
        onMove(current.key, target.key)
        offsetY -= (newOffset - current.offset)
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    fun end() {
        val key = draggingKey ?: return
        val dx = offsetX
        draggingKey = null
        offsetX = 0f
        offsetY = 0f
        val hold = onHold
        if (!moved && hold != null) hold(key) else onDrop(key, dx)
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
    if (!enabled) this else this
        .pointerInput(key) {
            detectDragGesturesAfterLongPress(
                onDragStart = { state.start(key) },
                onDrag = { change, amount ->
                    change.consume()
                    state.drag(amount.x, amount.y)
                },
                onDragEnd = { state.end() },
                onDragCancel = { state.end() },
            )
        }
        .then(
            if (state.draggingKey == key) {
                Modifier.zIndex(1f).graphicsLayer {
                    translationY = state.offsetY
                    shadowElevation = 12f
                }
            } else {
                Modifier
            },
        )
