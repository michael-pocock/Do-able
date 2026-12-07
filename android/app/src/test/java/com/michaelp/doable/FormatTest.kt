package com.michaelp.doable

import com.michaelp.doable.ui.Format
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class FormatTest {
    private val today = LocalDate.of(2026, 12, 7)

    @Test
    fun dueLabels() {
        assertEquals("Due today", Format.due("2026-12-07", today))
        assertEquals("Due tomorrow", Format.due("2026-12-08", today))
        assertEquals("Overdue, yesterday", Format.due("2026-12-06", today))
        assertEquals(null, Format.due(null, today))
        assertEquals(null, Format.due("garbage", today))
    }

    @Test
    fun repeatLabels() {
        assertEquals("Every week", Format.repeat("FREQ=WEEKLY"))
        assertEquals("Repeats", Format.repeat("FREQ=WEEKLY;INTERVAL=2"))
        assertEquals(null, Format.repeat(null))
    }
}
