package com.michaelp.doable

import com.michaelp.doable.ui.tasks.SwipeAction.COMPLETE
import com.michaelp.doable.ui.tasks.SwipeAction.DELETE
import com.michaelp.doable.ui.tasks.SwipeComplete
import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeCompleteTest {
    @Test
    fun parsesWithRightAsDefault() {
        assertEquals(SwipeComplete.RIGHT, SwipeComplete.parse(null))
        assertEquals(SwipeComplete.RIGHT, SwipeComplete.parse("garbage"))
        assertEquals(SwipeComplete.LEFT, SwipeComplete.parse("left"))
        assertEquals(SwipeComplete.OFF, SwipeComplete.parse("off"))
    }

    @Test
    fun oneWayCompletesAndTheOtherDeletes() {
        // (start to end, end to start); in right-to-left, start to end is a swipe left.
        assertEquals(COMPLETE to DELETE, SwipeComplete.RIGHT.actions(rtl = false))
        assertEquals(DELETE to COMPLETE, SwipeComplete.RIGHT.actions(rtl = true))
        assertEquals(DELETE to COMPLETE, SwipeComplete.LEFT.actions(rtl = false))
        assertEquals(COMPLETE to DELETE, SwipeComplete.LEFT.actions(rtl = true))
        assertEquals(null to null, SwipeComplete.OFF.actions(rtl = false))
    }
}
