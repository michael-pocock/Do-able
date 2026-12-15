package com.michaelp.doable.ui.tasks

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.filter

/**
 * Calls [onSwiped] once for each swipe the person makes on [state], with the side it went to.
 *
 * The swipe state is saved with the row (it lives in a lazy list), so a row that scrolled out
 * of view, or left the list, while it was still swiped comes back swiped: a task completed by a
 * swipe moves to the Completed section, often off screen, before it has slid back. Brought back
 * swiped, the row is settled without acting: before 0.53.0 that counted as a new swipe and ticked
 * the task again, so completed items came back and items put back on the list went away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OnSwiped(state: SwipeToDismissBoxState, onSwiped: suspend (SwipeToDismissBoxValue) -> Unit) {
    val action by rememberUpdatedState(onSwiped)
    LaunchedEffect(state) {
        if (state.currentValue != SwipeToDismissBoxValue.Settled) state.snapTo(SwipeToDismissBoxValue.Settled)
        snapshotFlow { state.currentValue }
            .filter { it != SwipeToDismissBoxValue.Settled }
            .collect { action(it) }
    }
}
