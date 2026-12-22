package com.michaelp.doable

import com.michaelp.doable.data.GroupEntity
import com.michaelp.doable.data.ListRow
import com.michaelp.doable.data.TaskRow
import com.michaelp.doable.ui.home.HomeRow
import com.michaelp.doable.ui.home.groupForSlot
import com.michaelp.doable.ui.home.homeEntries
import com.michaelp.doable.ui.home.homeLayout
import com.michaelp.doable.ui.home.homeRows
import com.michaelp.doable.ui.home.splitLeadingEmoji
import com.michaelp.doable.ui.tasks.listAsText
import com.michaelp.doable.ui.tasks.sortTasks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeDragTest {
    private fun list(id: String, position: String?, group: String? = null, open: Int = 0) =
        ListRow(id, id, null, null, null, "me", open, 1, position, group)

    // Home: a (top), Shopping [b, c], d (top)
    private val lists = listOf(list("a", "1"), list("b", "1", "g", open = 2), list("c", "2", "g", open = 3), list("d", "3"))
    private val groups = listOf(GroupEntity("g", "Shopping", position = "2"))
    private val entries = homeEntries(lists, groups)

    private fun keys(rows: List<HomeRow>) = rows.map { it.key }

    private fun move(rows: List<HomeRow>, key: String, to: Int) = rows.toMutableList().apply {
        add(to, removeAt(indexOfFirst { it.key == key }))
    }

    @Test
    fun rowsFollowOpenAndClosedGroups() {
        assertEquals(listOf("l-a", "g-g", "l-b", "l-c", "l-d"), keys(homeRows(entries, emptySet())))
        val closed = homeRows(entries, setOf("g"))
        assertEquals(listOf("l-a", "g-g", "l-d"), keys(closed))
        assertEquals(5, (closed[1] as HomeRow.Header).openCount)
        assertEquals(listOf("l-a", "g-g", "l-d"), keys(homeRows(entries, emptySet(), allClosed = true)))
    }

    @Test
    fun listsBelowADropStayInTheirGroup() {
        // a dropped between b and c: b and c (and a) all end up in Shopping, nothing moves out.
        val rows = move(homeRows(entries, emptySet()), "l-a", 2)
        val target = groupForSlot(rows, 2, outdent = false)
        val layout = homeLayout(rows, "a", target)
        assertEquals(listOf("b", "a", "c"), layout.groups["g"]?.map { it.id })
        assertEquals(listOf("g", "d"), layout.top.map { it.id })
        assertEquals(mapOf("a" to "g"), layout.moves)
    }

    @Test
    fun droppingDecidesTheGroup() {
        val rows = homeRows(entries, emptySet())
        // a dropped right under the Shopping header joins Shopping.
        val underHeader = move(rows, "l-a", 1)
        assertEquals("g", groupForSlot(underHeader, 1, outdent = false))
        // Just after Shopping's last list: a list of the group stays in it unless pulled left;
        // a list from outside does not slip in (it joins by being dropped on the header).
        assertEquals("g", groupForSlot(rows, 4, outdent = false, from = "g"))
        assertNull(groupForSlot(rows, 4, outdent = true, from = "g"))
        assertNull(groupForSlot(rows, 4, outdent = false, from = null))
        // b moved to the very top leaves the group.
        val top = move(rows, "l-b", 0)
        assertNull(groupForSlot(top, 0, outdent = false))
        // Between two lists of the group it stays in, even when pulled left.
        val middle = move(rows, "l-d", 3)
        assertEquals("g", groupForSlot(middle, 3, outdent = true))
        // Under a closed group's header: no group.
        val closed = homeRows(entries, setOf("g"))
        assertNull(groupForSlot(move(closed, "l-a", 1), 1, outdent = false))
    }

    @Test
    fun layoutAfterMovingIntoAGroup() {
        val rows = move(homeRows(entries, emptySet()), "l-a", 2) // after b inside Shopping
        val layout = homeLayout(rows, "a", "g")
        assertEquals(listOf("g", "d"), layout.top.map { it.id })
        assertEquals(listOf("b", "a", "c"), layout.groups.getValue("g").map { it.id })
        assertEquals(mapOf("a" to "g"), layout.moves)
    }

    @Test
    fun layoutAfterMovingAGroup() {
        val rows = move(homeRows(entries, emptySet(), allClosed = true), "g-g", 0)
        val layout = homeLayout(rows, null, null)
        assertEquals(listOf("g", "a", "d"), layout.top.map { it.id })
        assertEquals(emptyMap<String, String?>(), layout.moves)
        assertEquals(emptySet<String>(), layout.groups.keys)
    }

    @Test
    fun emojiTypedAtTheStartBecomesTheIcon() {
        assertEquals("🛒" to "Groceries", splitLeadingEmoji("🛒 Groceries"))
        assertEquals(null to "Groceries", splitLeadingEmoji(" Groceries "))
        assertEquals(null to "1st list", splitLeadingEmoji("1st list"))
        assertEquals("❤" to "Love", splitLeadingEmoji("❤ Love"))
    }

    private fun task(id: String, title: String, important: Boolean = false, due: String? = null, done: Boolean = false, created: String = "2026-01-01") =
        TaskRow(id, "l", title, "", important, due, null, id, created, if (done) "2026-02-01" else null, "L", 0, 0, false, null)

    @Test
    fun sortingKeepsOwnOrderForTies() {
        val tasks = listOf(task("1", "b"), task("2", "A", important = true, due = "2026-03-01"), task("3", "c", due = "2026-02-01"))
        assertEquals(listOf("2", "1", "3"), sortTasks(tasks, null).map { it.id }) // starred first
        assertEquals(listOf("2", "1", "3"), sortTasks(tasks, "importance").map { it.id })
        assertEquals(listOf("3", "2", "1"), sortTasks(tasks, "due").map { it.id })
        assertEquals(listOf("2", "1", "3"), sortTasks(tasks, "alpha").map { it.id })
        val shopping = listOf(
            task("a", "Milk").copy(quantity = "2"),
            task("b", "Eggs").copy(quantity = "12"),
            task("c", "Bread"),
            task("d", "Cheese").copy(quantity = "16 oz"),
        )
        assertEquals(listOf("d", "b", "a", "c"), sortTasks(shopping, "quantity").map { it.id })
    }

    @Test
    fun copyAsText() {
        val text = listAsText("Shopping", listOf(task("1", "Milk"), task("2", "Eggs", done = true)), withCompleted = true)
        assertEquals("Shopping\n◯ Milk\n\nCompleted\n✓ Eggs", text)
    }
}
