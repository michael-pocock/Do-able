package com.michaelp.doable

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.michaelp.doable.ui.tasks.OnSwiped
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A swipe acts once: a row brought back still swiped (saved state) must not tick its task again. */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class SwipeOnceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun swipeBroughtBackFromSavedStateDoesNotActAgain() {
        val restorer = StateRestorationTester(compose)
        val swipes = mutableListOf<SwipeToDismissBoxValue>()
        lateinit var state: SwipeToDismissBoxState
        lateinit var scope: CoroutineScope
        restorer.setContent {
            state = rememberSwipeToDismissBoxState()
            scope = rememberCoroutineScope()
            // Like a completed task's row, which leaves the screen before it has slid back.
            OnSwiped(state) { swipes += it }
        }

        compose.runOnIdle { scope.launch { state.snapTo(SwipeToDismissBoxValue.StartToEnd) } }
        compose.waitForIdle()
        assertEquals(listOf(SwipeToDismissBoxValue.StartToEnd), swipes)

        // The row comes back (scrolled into view again) with its saved, still swiped, state.
        restorer.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(listOf(SwipeToDismissBoxValue.StartToEnd), swipes)
        compose.runOnIdle { assertEquals(SwipeToDismissBoxValue.Settled, state.currentValue) }

        // A new swipe still counts.
        compose.runOnIdle { scope.launch { state.snapTo(SwipeToDismissBoxValue.EndToStart) } }
        compose.waitForIdle()
        assertEquals(listOf(SwipeToDismissBoxValue.StartToEnd, SwipeToDismissBoxValue.EndToStart), swipes)
    }
}
