package com.michaelp.doable

import com.michaelp.doable.data.ReminderAlarm
import com.michaelp.doable.reminders.ReminderScheduler
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.OffsetDateTime

class ReminderPlanTest {
    private fun alarm(id: String, at: String) = ReminderAlarm(id, at, "Task $id", "Tasks")

    @Test
    fun onlyRemindersStillToComeAreSet() {
        val now = OffsetDateTime.parse("2026-12-09T10:00:00+01:00").toInstant().toEpochMilli()
        val plan = ReminderScheduler.plan(
            listOf(
                alarm("past", "2026-12-09T09:59:00+01:00"),
                alarm("soon", "2026-12-09T09:30:00Z"), // 10:30 in +01:00
                alarm("broken", "not a time"),
            ),
            now,
        )
        assertEquals(setOf("soon"), plan.keys)
        assertEquals(now + 30 * 60_000, plan.getValue("soon").first)
    }
}
