package com.michaelp.doable

import com.michaelp.doable.data.TaskRow
import com.michaelp.doable.ui.tasks.listAsText
import org.junit.Assert.assertEquals
import org.junit.Test

class ListAsTextTest {
    private fun task(title: String, completedAt: String? = null, quantity: String? = null) =
        TaskRow(title, "l", title, "", false, null, null, title, "2026-01-01", completedAt, "L", 0, 0, false, null, quantity)

    private val tasks = listOf(
        task("Oat milk", quantity = "2"),
        task("Bread", completedAt = "2026-01-02"),
        task("Eggs"),
    )

    @Test
    fun sendsOnlyOpenTasksByDefault() {
        assertEquals("Groceries\n◯ Oat milk (2)\n◯ Eggs", listAsText("Groceries", tasks))
    }

    @Test
    fun addsCompletedTasksWhenAsked() {
        assertEquals(
            "Groceries\n◯ Oat milk (2)\n◯ Eggs\n\nCompleted\n✓ Bread",
            listAsText("Groceries", tasks, withCompleted = true),
        )
    }
}
