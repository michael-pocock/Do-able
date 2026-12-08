package com.michaelp.doable.ui.home

import com.michaelp.doable.data.GroupEntity
import com.michaelp.doable.data.ListRow
import com.michaelp.doable.data.Repository

/** One row of the lists part of Home: a group header, or a list (inside a group or not). */
sealed interface HomeRow {
    val key: String

    data class Header(val group: GroupEntity, val open: Boolean, val openCount: Int) : HomeRow {
        override val key get() = "g-" + group.id
    }

    data class Item(val list: ListRow, val groupId: String?) : HomeRow {
        override val key get() = "l-" + list.id
    }
}

/** The rows Home shows; a closed group hides its lists. With [allClosed], every group is shown closed (while a group is dragged). */
fun homeRows(entries: List<HomeEntry>, closed: Set<String>, allClosed: Boolean = false): List<HomeRow> = buildList {
    for (entry in entries) {
        when (entry) {
            is HomeEntry.ListEntry -> add(HomeRow.Item(entry.list, null))
            is HomeEntry.GroupEntry -> {
                val open = !allClosed && entry.group.id !in closed
                add(HomeRow.Header(entry.group, open, entry.lists.sumOf { it.openCount }))
                if (open) entry.lists.forEach { add(HomeRow.Item(it, entry.group.id)) }
            }
        }
    }
}

/**
 * The group a list dropped at [index] of [rows] joins. Right under an open group's header or
 * between its lists: that group. Just after a group's last list: that group only when the list
 * was already in it ([from]) and isn't pulled to the left ([outdent]), so a list from outside
 * never slips into a group by landing under it. Anywhere else: no group. (Dropping a list on a
 * group's header adds it to that group too; see HomeScreen.)
 */
fun groupForSlot(rows: List<HomeRow>, index: Int, outdent: Boolean, from: String? = null): String? {
    val prev = rows.getOrNull(index - 1) ?: return null
    val next = rows.getOrNull(index + 1)
    return when (prev) {
        is HomeRow.Header -> if (prev.open) prev.group.id else null
        is HomeRow.Item -> {
            val g = prev.groupId ?: return null
            val nextInSame = next is HomeRow.Item && next.groupId == g
            if (nextInSame || (g == from && !outdent)) g else null
        }
    }
}

/** What a drop changes: the new top-level order, the order inside each shown group, and group moves. */
data class HomeLayout(
    val top: List<Repository.OrderItem>,
    val groups: Map<String, List<Repository.OrderItem>>,
    val moves: Map<String, String?>,
)

/** Reads the layout from rows after a drag; [movedList] joins [movedTo]. */
fun homeLayout(rows: List<HomeRow>, movedList: String?, movedTo: String?): HomeLayout {
    val top = mutableListOf<Repository.OrderItem>()
    val groups = linkedMapOf<String, MutableList<Repository.OrderItem>>()
    val moves = mutableMapOf<String, String?>()
    for (row in rows) {
        when (row) {
            is HomeRow.Header -> {
                top += Repository.OrderItem(row.group.id, isGroup = true, position = row.group.position)
                if (row.open) groups.getOrPut(row.group.id) { mutableListOf() }
            }
            is HomeRow.Item -> {
                val group = if (row.list.id == movedList) movedTo else row.groupId
                if (row.list.id == movedList && group != row.list.groupId) moves[row.list.id] = group
                val item = Repository.OrderItem(row.list.id, isGroup = false, position = row.list.position)
                if (group == null) top += item else groups.getOrPut(group) { mutableListOf() } += item
            }
        }
    }
    return HomeLayout(top, groups, moves)
}
