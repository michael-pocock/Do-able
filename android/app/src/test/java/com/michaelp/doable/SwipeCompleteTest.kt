package com.michaelp.doable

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
    fun rightMeansOnScreenRightInBothDirections() {
        // (start to end, end to start)
        assertEquals(true to false, SwipeComplete.RIGHT.directions(rtl = false))
        assertEquals(false to true, SwipeComplete.RIGHT.directions(rtl = true))
        assertEquals(false to true, SwipeComplete.LEFT.directions(rtl = false))
        assertEquals(true to false, SwipeComplete.LEFT.directions(rtl = true))
        assertEquals(false to false, SwipeComplete.OFF.directions(rtl = false))
    }
}
