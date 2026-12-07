package com.michaelp.doable.data

import androidx.room.withTransaction
import com.michaelp.doable.util.Positions
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Every change the person makes: written to Room at once (so the screen updates
 * offline) and queued in the outbox with the values seen before the edit.
 */
class Repository(private val db: AppDatabase, private val onQueued: () -> Unit) {
    val dao = db.dao()

    fun today(): String = LocalDate.now().toString()

    suspend fun userId(): String? = dao.meta(META_USER_ID)

    // -- reads used by screens ---------------------------------------------

    fun lists(): Flow<List<ListRow>> = dao.observeLists()
    fun smartCounts(): Flow<SmartCounts> = dao.observeSmartCounts(today())

    // -- lists ---------------------------------------------------------------

    suspend fun createList(name: String): String {
        val id = UUID.randomUUID().toString()
        val me = userId() ?: ""
        db.withTransaction {
            dao.upsertLists(listOf(ListEntity(id = id, name = name, ownerId = me, createdAt = now())))
            dao.upsertMembers(listOf(MemberEntity(listId = id, userId = me, role = "owner")))
            val position = Positions.after(dao.lastListPosition())
            dao.upsertListPrefs(listOf(ListPrefEntity(listId = id, position = position)))
            queue("list", "create", id, mapOf("name" to str(name)))
            queue("list_pref", "create", id, mapOf("position" to str(position)))
        }
        return id
    }

    suspend fun renameList(id: String, name: String) = db.withTransaction {
        val current = dao.list(id) ?: return@withTransaction
        if (current.name == name) return@withTransaction
        dao.upsertLists(listOf(current.copy(name = name)))
        queue("list", "update", id, mapOf("name" to str(name)), mapOf("name" to str(current.name)))
    }

    suspend fun deleteList(id: String) = db.withTransaction {
        val current = dao.list(id) ?: return@withTransaction
        dao.upsertLists(listOf(current.copy(deleted = true)))
        queue("list", "delete", id, emptyMap())
    }

    suspend fun setListIcon(id: String, icon: String?) = db.withTransaction {
        val current = dao.list(id) ?: return@withTransaction
        if (current.icon == icon) return@withTransaction
        dao.upsertLists(listOf(current.copy(icon = icon)))
        queue("list", "update", id, mapOf("icon" to (icon?.let(::str) ?: JsonNull)))
    }

    /** Puts a list into a group (or back to the top level with null), at the end. */
    suspend fun setListGroup(listId: String, groupId: String?) = db.withTransaction {
        val current = dao.listPref(listId) ?: ListPrefEntity(listId = listId)
        if (current.groupId == groupId && !current.deleted) return@withTransaction
        val position = Positions.after(if (groupId != null) dao.lastPositionInGroup(groupId) else topLevelLast())
        dao.upsertListPrefs(listOf(current.copy(groupId = groupId, position = position, deleted = false)))
        queue("list_pref", "update", listId, mapOf("group_id" to (groupId?.let(::str) ?: JsonNull), "position" to str(position)))
    }

    // -- groups (personal folders of lists) ------------------------------------

    fun groups(): Flow<List<GroupEntity>> = dao.observeGroups()

    suspend fun createGroup(name: String): String {
        val id = UUID.randomUUID().toString()
        db.withTransaction {
            val position = Positions.after(topLevelLast())
            dao.upsertGroups(listOf(GroupEntity(id = id, name = name, position = position)))
            queue("group", "create", id, mapOf("name" to str(name), "position" to str(position)))
        }
        return id
    }

    suspend fun renameGroup(id: String, name: String) = db.withTransaction {
        val current = dao.group(id) ?: return@withTransaction
        dao.upsertGroups(listOf(current.copy(name = name)))
        queue("group", "update", id, mapOf("name" to str(name)))
    }

    /** Deletes a group; its lists move back to the top level (the server does the same). */
    suspend fun deleteGroup(id: String) = db.withTransaction {
        val current = dao.group(id) ?: return@withTransaction
        dao.upsertGroups(listOf(current.copy(deleted = true)))
        dao.upsertListPrefs(dao.prefsInGroup(id).map { it.copy(groupId = null) })
        queue("group", "delete", id, emptyMap())
    }

    /** One entry in a reorderable container: a list or a group. */
    data class OrderItem(val id: String, val isGroup: Boolean, val position: String?)

    /**
     * Saves a new order for the items of one container (the top level, or one group).
     * Positions are renumbered in order; only items whose position changes are sent.
     */
    suspend fun reorder(items: List<OrderItem>) = db.withTransaction {
        var last: String? = null
        for (item in items) {
            val keep = item.position
            val position = if (keep != null && (last == null || keep > last!!)) keep else Positions.after(last)
            last = position
            if (position == keep) continue
            if (item.isGroup) {
                val g = dao.group(item.id) ?: continue
                dao.upsertGroups(listOf(g.copy(position = position)))
                queue("group", "update", item.id, mapOf("position" to str(position)))
            } else {
                val p = dao.listPref(item.id) ?: ListPrefEntity(listId = item.id)
                dao.upsertListPrefs(listOf(p.copy(position = position, deleted = false)))
                queue("list_pref", "update", item.id, mapOf("position" to str(position)))
            }
        }
    }

    private suspend fun topLevelLast(): String? =
        listOfNotNull(dao.lastListPosition(), dao.lastGroupPosition()).maxOrNull()

    suspend fun setShowCompleted(listId: String, show: Boolean) = db.withTransaction {
        val current = dao.listPref(listId) ?: ListPrefEntity(listId = listId)
        dao.upsertListPrefs(listOf(current.copy(showCompleted = show, deleted = false)))
        queue("list_pref", "update", listId, mapOf("show_completed" to JsonPrimitive(show)))
    }

    // -- tasks ---------------------------------------------------------------

    suspend fun addTask(
        listId: String,
        title: String,
        important: Boolean = false,
        due: String? = null,
        myDay: Boolean = false,
    ): String {
        val id = UUID.randomUUID().toString()
        db.withTransaction {
            val position = Positions.after(dao.lastTaskPosition(listId))
            val task = TaskEntity(
                id = id, listId = listId, title = title, important = important, due = due,
                position = position, createdAt = now(), createdBy = userId(),
            )
            dao.upsertTasks(listOf(task))
            val values = buildMap {
                put("list_id", str(listId))
                put("title", str(title))
                put("position", str(position))
                if (important) put("important", JsonPrimitive(true))
                if (due != null) put("due", str(due))
            }
            queue("task", "create", id, values)
            if (myDay) {
                dao.upsertMyDay(listOf(MyDayEntity(taskId = id, date = today())))
                queue("my_day", "create", id, mapOf("date" to str(today())))
            }
        }
        return id
    }

    /** Changes some fields of a task. Values use the server's field names. */
    suspend fun updateTask(id: String, values: Map<String, JsonElement>) = db.withTransaction {
        val current = dao.task(id) ?: return@withTransaction
        val base = values.keys.associateWith { taskField(current, it) }
        val changed = values.filter { (k, v) -> base[k] != v }
        if (changed.isEmpty()) return@withTransaction
        dao.upsertTasks(listOf(ServerRows.applyToTask(current, changed)))
        queue("task", "update", id, changed, base.filterKeys { it in changed })
    }

    suspend fun setCompleted(id: String, done: Boolean) =
        updateTask(id, mapOf("completed_at" to if (done) str(now()) else JsonNull))

    suspend fun setImportant(id: String, important: Boolean) =
        updateTask(id, mapOf("important" to JsonPrimitive(important)))

    suspend fun setTitle(id: String, title: String) = updateTask(id, mapOf("title" to str(title)))
    suspend fun setNotes(id: String, notes: String) = updateTask(id, mapOf("notes" to str(notes)))
    suspend fun setDue(id: String, due: LocalDate?) = updateTask(id, mapOf("due" to (due?.let { str(it.toString()) } ?: JsonNull)))
    suspend fun setRecurrence(id: String, rule: String?) = updateTask(id, mapOf("recurrence" to (rule?.let(::str) ?: JsonNull)))

    suspend fun moveTask(id: String, listId: String) {
        val position = Positions.after(dao.lastTaskPosition(listId))
        updateTask(id, mapOf("list_id" to str(listId), "position" to str(position)))
    }

    suspend fun deleteTask(id: String) = db.withTransaction {
        val current = dao.task(id) ?: return@withTransaction
        dao.upsertTasks(listOf(current.copy(deleted = true)))
        queue("task", "delete", id, emptyMap())
    }

    suspend fun restoreTask(id: String) = db.withTransaction {
        val current = dao.task(id) ?: return@withTransaction
        dao.upsertTasks(listOf(current.copy(deleted = false)))
        queue("task", "restore", id, emptyMap())
    }

    // -- steps ---------------------------------------------------------------

    suspend fun addStep(taskId: String, title: String) = db.withTransaction {
        val id = UUID.randomUUID().toString()
        val position = Positions.after(dao.lastStepPosition(taskId))
        dao.upsertSteps(listOf(StepEntity(id = id, taskId = taskId, title = title, position = position)))
        queue("step", "create", id, mapOf("task_id" to str(taskId), "title" to str(title), "position" to str(position)))
    }

    suspend fun setStepDone(id: String, done: Boolean) = updateStep(id, mapOf("done" to JsonPrimitive(done)))
    suspend fun setStepTitle(id: String, title: String) = updateStep(id, mapOf("title" to str(title)))

    private suspend fun updateStep(id: String, values: Map<String, JsonElement>) = db.withTransaction {
        val current = dao.step(id) ?: return@withTransaction
        val base = mapOf("title" to str(current.title), "done" to JsonPrimitive(current.done)).filterKeys { it in values }
        dao.upsertSteps(listOf(ServerRows.applyToStep(current, values)))
        queue("step", "update", id, values, base)
    }

    suspend fun deleteStep(id: String) = db.withTransaction {
        val current = dao.step(id) ?: return@withTransaction
        dao.upsertSteps(listOf(current.copy(deleted = true)))
        queue("step", "delete", id, emptyMap())
    }

    // -- per-person rows -----------------------------------------------------

    suspend fun setInMyDay(taskId: String, inMyDay: Boolean) = db.withTransaction {
        if (inMyDay) {
            dao.upsertMyDay(listOf(MyDayEntity(taskId = taskId, date = today())))
            queue("my_day", "create", taskId, mapOf("date" to str(today())))
        } else {
            dao.upsertMyDay(listOf(MyDayEntity(taskId = taskId, date = today(), deleted = true)))
            queue("my_day", "delete", taskId, emptyMap())
        }
    }

    suspend fun setReminder(taskId: String, at: OffsetDateTime?) = db.withTransaction {
        if (at != null) {
            val text = at.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
            dao.upsertReminders(listOf(ReminderEntity(taskId = taskId, remindAt = text)))
            queue("reminder", "create", taskId, mapOf("remind_at" to str(text)))
        } else {
            val current = dao.reminder(taskId) ?: return@withTransaction
            dao.upsertReminders(listOf(current.copy(deleted = true)))
            queue("reminder", "delete", taskId, emptyMap())
        }
    }

    // -- helpers -------------------------------------------------------------

    private suspend fun queue(
        entity: String,
        op: String,
        id: String,
        values: Map<String, JsonElement>,
        base: Map<String, JsonElement> = emptyMap(),
    ) {
        dao.enqueue(entity, op, id, JsonObject(values).toString(), JsonObject(base).toString())
        onQueued()
    }

    companion object {
        const val META_USER_ID = "user_id"
        const val META_USER_NAME = "user_name"
        const val META_REV = "rev"
        const val META_USERS = "users"

        fun now(): String = OffsetDateTime.now(ZoneOffset.UTC).withNano(0).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

        private fun str(value: String) = JsonPrimitive(value)

        fun taskField(t: TaskEntity, key: String): JsonElement = when (key) {
            "title" -> JsonPrimitive(t.title)
            "notes" -> JsonPrimitive(t.notes)
            "important" -> JsonPrimitive(t.important)
            "due" -> t.due?.let(::JsonPrimitive) ?: JsonNull
            "recurrence" -> t.recurrence?.let(::JsonPrimitive) ?: JsonNull
            "position" -> JsonPrimitive(t.position)
            "list_id" -> JsonPrimitive(t.listId)
            "completed_at" -> t.completedAt?.let(::JsonPrimitive) ?: JsonNull
            else -> JsonNull
        }
    }
}
