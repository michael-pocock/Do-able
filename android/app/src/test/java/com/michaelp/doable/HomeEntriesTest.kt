package com.michaelp.doable

import com.michaelp.doable.data.GroupEntity
import com.michaelp.doable.data.ListRow
import com.michaelp.doable.ui.home.HomeEntry
import com.michaelp.doable.ui.home.firstGrapheme
import com.michaelp.doable.ui.home.homeEntries
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeEntriesTest {
    private fun list(id: String, position: String?, group: String? = null, inbox: Boolean = false) =
        ListRow(id, id, null, null, if (inbox) "me" else null, "me", 0, 1, position, group)

    @Test
    fun groupsAndListsShareOneOrder() {
        val entries = homeEntries(
            listOf(list("inbox", null, inbox = true), list("a", "V"), list("b", "k"), list("c", "a", group = "g"), list("d", null)),
            listOf(GroupEntity("g", "Shopping", position = "c")),
        )
        assertEquals(listOf("a", "g", "b", "d"), entries.map {
            when (it) {
                is HomeEntry.ListEntry -> it.list.id
                is HomeEntry.GroupEntry -> it.group.id
            }
        })
        val group = entries[1] as HomeEntry.GroupEntry
        assertEquals(listOf("c"), group.lists.map { it.id })
    }

    @Test
    fun listInMissingGroupShowsAtTopLevel() {
        val entries = homeEntries(listOf(list("a", "V", group = "gone")), emptyList())
        assertEquals("a", (entries.single() as HomeEntry.ListEntry).list.id)
    }

    @Test
    fun iconTakesFirstCharacter() {
        assertEquals("🎄", firstGrapheme("🎄🎄"))
        assertEquals("🛠️", firstGrapheme(" 🛠️ tools"))
        assertEquals(null, firstGrapheme("  "))
    }
}
