package com.michaelp.doable.ui.tasks

import com.michaelp.doable.data.TaskRow

/**
 * Search inside one list: a task matches when every word of the query appears in its title,
 * notes or quantity, ignoring case. A blank query matches everything.
 */
fun matchesFind(task: TaskRow, query: String): Boolean {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return true
    val text = listOfNotNull(task.title, task.notes, task.quantity).joinToString("\n")
    return words.all { text.contains(it, ignoreCase = true) }
}
