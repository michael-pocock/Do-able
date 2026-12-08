package com.michaelp.doable

import com.michaelp.doable.data.TaskRow
import com.michaelp.doable.ui.tasks.matchesFind
import org.junit.Assert.assertEquals
import org.junit.Test

class ListFindTest {
    private fun task(title: String, notes: String = "", quantity: String? = null) =
        TaskRow(title, "l", title, notes, false, null, null, title, "2026-01-01", null, "L", 0, 0, false, null, quantity)

    @Test
    fun everyWordMustMatchTitleNotesOrQuantity() {
        val tasks = listOf(
            task("Oat milk", quantity = "2"),
            task("Call plumber", notes = "Kitchen tap drips"),
            task("Milk chocolate", quantity = "16 oz"),
        )
        fun find(q: String) = tasks.filter { matchesFind(it, q) }.map { it.title }
        assertEquals(listOf("Oat milk", "Call plumber", "Milk chocolate"), find("  "))
        assertEquals(listOf("Oat milk", "Milk chocolate"), find("MILK"))
        assertEquals(listOf("Call plumber"), find("kitchen plumber"))
        assertEquals(listOf("Milk chocolate"), find("milk oz"))
        assertEquals(emptyList<String>(), find("bread"))
    }
}
