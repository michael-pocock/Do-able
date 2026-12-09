package com.michaelp.doable.data

import androidx.room.withTransaction
import com.michaelp.doable.util.Positions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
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

    /** Today's date, again just after each midnight, so My Day and the counts move on by themselves. */
    fun todayFlow(): Flow<String> = flow {
        while (true) {
            emit(today())
            val next = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            delay((next - System.currentTimeMillis()).coerceAtLeast(0) + 1_000)
        }
    }.distinctUntilChanged()

    suspend fun userId(): String? = dao.meta(META_USER_ID)

    // -- reads used by screens ---------------------------------------------

    fun lists(): Flow<List<ListRow>> = dao.observeLists()
    @OptIn(ExperimentalCoroutinesApi::class)
    fun smartCounts(): Flow<SmartCounts> = todayFlow().flatMapLatest { dao.observeSmartCounts(it) }

    // -- lists ---------------------------------------------------------------

    suspend fun createList(name: String, icon: String? = null, color: String? = null, kind: String = "tasks"): String {
        val id = UUID.randomUUID().toString()
        val me = userId() ?: ""
        db.withTransaction {
            dao.upsertLists(listOf(ListEntity(id = id, name = name, icon = icon, color = color, ownerId = me, createdAt = now(), kind = kind)))
            dao.upsertMembers(listOf(MemberEntity(listId = id, userId = me, role = "owner")))
            val position = Positions.after(topLevelLast())
            dao.upsertListPrefs(listOf(ListPrefEntity(listId = id, position = position)))
            val values = buildMap {
                put("name", str(name))
                if (icon != null) put("icon", str(icon))
                if (color != null) put("color", str(color))
                if (kind != "tasks") put("kind", str(kind))
            }
            queue("list", "create", id, values)
            queue("list_pref", "create", id, mapOf("position" to str(position)))
        }
        return id
    }

    /** Changes a list's name, emoji and colour together (the Rename dialog). */
    suspend fun updateList(id: String, name: String, icon: String?, color: String?) = db.withTransaction {
        val current = dao.list(id) ?: return@withTransaction
        val values = buildMap<String, JsonElement> {
            if (current.name != name) put("name", str(name))
            if (current.icon != icon) put("icon", icon?.let(::str) ?: JsonNull)
            if (current.color != color) put("color", color?.let(::str) ?: JsonNull)
        }
        if (values.isEmpty()) return@withTransaction
        val base = buildMap<String, JsonElement> {
            if ("name" in values) put("name", str(current.name))
            if ("icon" in values) put("icon", current.icon?.let(::str) ?: JsonNull)
            if ("color" in values) put("color", current.color?.let(::str) ?: JsonNull)
        }
        dao.upsertLists(listOf(current.copy(name = name, icon = icon, color = color)))
        queue("list", "update", id, values, base)
    }

    /** Makes a list a task list or a shopping list. Nothing is lost: the other type's fields are only hidden. */
    suspend fun setListKind(id: String, kind: String) = db.withTransaction {
        val current = dao.list(id) ?: return@withTransaction
        if (current.kind == kind || current.inboxOf != null) return@withTransaction
        dao.upsertLists(listOf(current.copy(kind = kind)))
        queue("list", "update", id, mapOf("kind" to str(kind)), mapOf("kind" to str(current.kind)))
    }

    /** Switches the list setting that keeps only the latest completed item of each name. */
    suspend fun setListDedup(id: String, on: Boolean) = db.withTransaction {
        val current = dao.list(id) ?: return@withTransaction
        if (current.dedupDone == on) return@withTransaction
        dao.upsertLists(listOf(current.copy(dedupDone = on)))
        queue("list", "update", id, mapOf("dedup_done" to JsonPrimitive(on)), mapOf("dedup_done" to JsonPrimitive(current.dedupDone)))
    }

    /** Items bought before in my shopping lists, for quick typing: the latest quantity of each name. */
    suspend fun shoppingSuggestions(prefix: String): List<Pair<String, String?>> {
        val p = prefix.trim()
        if (p.isEmpty()) return emptyList()
        val pattern = p.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        return dao.shoppingSuggestions(pattern).filter { !it.title.equals(p, ignoreCase = true) }.map { it.title to it.quantity }
    }

    /** A new list of mine with the same name, emoji, colour and tasks (open and done, with steps). */
    suspend fun duplicateList(id: String): String? {
        val source = dao.list(id) ?: return null
        val newId = createList(source.name + " copy", source.icon, source.color, source.kind)
        db.withTransaction {
            val me = userId()
            for (t in dao.tasksOfList(id)) {
                val taskId = UUID.randomUUID().toString()
                dao.upsertTasks(listOf(t.copy(id = taskId, listId = newId, createdAt = now(), createdBy = me, rev = 0)))
                val values = buildMap {
                    put("list_id", str(newId))
                    put("title", str(t.title))
                    put("position", str(t.position))
                    if (t.notes.isNotEmpty()) put("notes", str(t.notes))
                    if (t.important) put("important", JsonPrimitive(true))
                    t.quantity?.let { put("quantity", str(it)) }
                    t.due?.let { put("due", str(it)) }
                    t.recurrence?.let { put("recurrence", str(it)) }
                    t.completedAt?.let { put("completed_at", str(it)) }
                }
                queue("task", "create", taskId, values)
                for (st in dao.stepsOfTask(t.id)) {
                    val stepId = UUID.randomUUID().toString()
                    dao.upsertSteps(listOf(st.copy(id = stepId, taskId = taskId, rev = 0)))
                    queue(
                        "step", "create", stepId,
                        mapOf("task_id" to str(taskId), "title" to str(st.title), "position" to str(st.position), "done" to JsonPrimitive(st.done)),
                    )
                }
            }
        }
        return newId
    }

    /** How a list's tasks are sorted for me: null is my own order. */
    suspend fun setSort(listId: String, sort: String?) = db.withTransaction {
        val current = dao.listPref(listId) ?: ListPrefEntity(listId = listId)
        if (current.sort == sort && !current.deleted) return@withTransaction
        dao.upsertListPrefs(listOf(current.copy(sort = sort, deleted = false)))
        queue("list_pref", "update", listId, mapOf("sort" to (sort?.let(::str) ?: JsonNull)))
    }

    /** Saves Home after a drag: moves between groups first, then the order of each container. */
    suspend fun applyHomeLayout(top: List<OrderItem>, groups: Map<String, List<OrderItem>>, moves: Map<String, String?>) =
        db.withTransaction {
            for ((listId, groupId) in moves) {
                val current = dao.listPref(listId) ?: ListPrefEntity(listId = listId)
                dao.upsertListPrefs(listOf(current.copy(groupId = groupId, deleted = false)))
                queue("list_pref", "update", listId, mapOf("group_id" to (groupId?.let(::str) ?: JsonNull)))
            }
            reorder(top)
            groups.values.forEach { reorder(it) }
        }

    /**
     * A task was dragged to a new place among [ordered] (the open tasks, top to bottom).
     * It gets a position between its new neighbours; if they are out of order, the list is renumbered.
     */
    suspend fun moveTaskTo(ordered: List<Pair<String, String>>, movedId: String) = db.withTransaction {
        val i = ordered.indexOfFirst { it.first == movedId }
        if (i < 0) return@withTransaction
        val prev = ordered.getOrNull(i - 1)?.second?.takeIf { it.isNotEmpty() }
        val next = ordered.getOrNull(i + 1)?.second?.takeIf { it.isNotEmpty() }
        val prevMissing = i > 0 && prev == null
        val nextMissing = i < ordered.lastIndex && next == null
        if (!prevMissing && !nextMissing && (prev == null || next == null || prev < next)) {
            updateTask(movedId, mapOf("position" to str(Positions.between(prev, next))))
            return@withTransaction
        }
        var last: String? = null
        for ((id, position) in ordered) {
            val keep = position.takeIf { it.isNotEmpty() && (last == null || it > last!!) }
            val p = keep ?: Positions.after(last)
            last = p
            if (p != position) updateTask(id, mapOf("position" to str(p)))
        }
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
                // The group goes along, so the server can never keep an older one for this list.
                queue("list_pref", "update", item.id, mapOf("group_id" to (p.groupId?.let(::str) ?: JsonNull), "position" to str(position)))
            }
        }
    }

    /**
     * Sends this phone's folders and list order to the server once. Before 0.29.0 the server
     * refused a folder's new position and, with it, the rest of that drag's changes, so it could
     * hold older folders for some lists than the phone shows; the next reorder then moved them out.
     */
    suspend fun resendHomeLayoutOnce() = db.withTransaction {
        if (dao.meta(META_LAYOUT_RESENT) != null) return@withTransaction
        // Only creates (a no-op for a folder the server has): a position-only folder update would
        // still sink the whole batch on a server older than 0.29.0.
        for (g in dao.liveGroups()) {
            val values = buildMap {
                put("name", str(g.name))
                g.position?.let { put("position", str(it)) }
            }
            queue("group", "create", g.id, values)
        }
        for (p in dao.livePrefs()) {
            val values = buildMap {
                put("group_id", p.groupId?.let(::str) ?: JsonNull)
                p.position?.let { put("position", str(it)) }
            }
            queue("list_pref", "update", p.listId, values)
        }
        dao.setMeta(MetaEntity(META_LAYOUT_RESENT, "1"))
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
        quantity: String? = null,
    ): String {
        val id = UUID.randomUUID().toString()
        db.withTransaction {
            val position = Positions.after(dao.lastTaskPosition(listId))
            val task = TaskEntity(
                id = id, listId = listId, title = title, important = important, due = due,
                position = position, createdAt = now(), createdBy = userId(), quantity = quantity,
            )
            dao.upsertTasks(listOf(task))
            val values = buildMap {
                put("list_id", str(listId))
                put("title", str(title))
                put("position", str(position))
                if (important) put("important", JsonPrimitive(true))
                if (due != null) put("due", str(due))
                if (quantity != null) put("quantity", str(quantity))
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

    /** Assigns a task to a member of its list, or to nobody (null). */
    suspend fun setAssignee(id: String, userId: String?) =
        updateTask(id, mapOf("assignee" to (userId?.let(::str) ?: JsonNull)))

    suspend fun setTitle(id: String, title: String) = updateTask(id, mapOf("title" to str(title)))
    suspend fun setNotes(id: String, notes: String) = updateTask(id, mapOf("notes" to str(notes)))
    suspend fun setDue(id: String, due: LocalDate?) = updateTask(id, mapOf("due" to (due?.let { str(it.toString()) } ?: JsonNull)))
    suspend fun setQuantity(id: String, quantity: String?) =
        updateTask(id, mapOf("quantity" to (quantity?.trim()?.takeIf { it.isNotEmpty() }?.take(32)?.let(::str) ?: JsonNull)))
    suspend fun setRecurrence(id: String, rule: String?) = updateTask(id, mapOf("recurrence" to (rule?.let(::str) ?: JsonNull)))

    suspend fun moveTask(id: String, listId: String) {
        val position = Positions.after(dao.lastTaskPosition(listId))
        updateTask(id, mapOf("list_id" to str(listId), "position" to str(position)))
    }

    // -- several tasks at once (selection) --------------------------------------

    /** Moves tasks to the end of another list, keeping their order. */
    suspend fun moveTasks(ids: List<String>, listId: String) = db.withTransaction {
        var last = dao.lastTaskPosition(listId)
        for (id in ids) {
            val t = dao.task(id) ?: continue
            if (t.listId == listId) continue
            last = Positions.after(last)
            updateTask(id, mapOf("list_id" to str(listId), "position" to str(last)))
        }
    }

    /** Copies tasks, with their steps, to the end of a list (the same list makes a second copy). */
    suspend fun copyTasks(ids: List<String>, listId: String) = db.withTransaction {
        val me = userId()
        var last = dao.lastTaskPosition(listId)
        for (id in ids) {
            val t = dao.task(id) ?: continue
            val taskId = UUID.randomUUID().toString()
            last = Positions.after(last)
            dao.upsertTasks(listOf(t.copy(id = taskId, listId = listId, position = last, createdAt = now(), createdBy = me, rev = 0)))
            val values = buildMap {
                put("list_id", str(listId))
                put("title", str(t.title))
                put("position", str(last))
                if (t.notes.isNotEmpty()) put("notes", str(t.notes))
                if (t.important) put("important", JsonPrimitive(true))
                t.quantity?.let { put("quantity", str(it)) }
                t.due?.let { put("due", str(it)) }
                t.recurrence?.let { put("recurrence", str(it)) }
                t.completedAt?.let { put("completed_at", str(it)) }
            }
            queue("task", "create", taskId, values)
            for (st in dao.stepsOfTask(t.id)) {
                if (st.deleted) continue
                val stepId = UUID.randomUUID().toString()
                dao.upsertSteps(listOf(st.copy(id = stepId, taskId = taskId, rev = 0)))
                queue(
                    "step", "create", stepId,
                    mapOf("task_id" to str(taskId), "title" to str(st.title), "position" to str(st.position), "done" to JsonPrimitive(st.done)),
                )
            }
        }
    }

    suspend fun setImportant(ids: Collection<String>, important: Boolean) = db.withTransaction {
        for (id in ids) {
            if (dao.task(id)?.important != important) updateTask(id, mapOf("important" to JsonPrimitive(important)))
        }
    }

    suspend fun deleteTasks(ids: Collection<String>) = db.withTransaction { ids.forEach { deleteTask(it) } }

    suspend fun restoreTasks(ids: Collection<String>) = db.withTransaction { ids.forEach { restoreTask(it) } }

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

    /** Brings a task back from the recycle bin, also when this phone never had it; its steps follow from the server. */
    suspend fun restoreFromBin(task: TaskEntity) = db.withTransaction {
        dao.upsertTasks(listOf((dao.task(task.id) ?: task).copy(deleted = false)))
        queue("task", "restore", task.id, emptyMap())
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
        const val META_LAYOUT_RESENT = "layout_resent_v29"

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
            "quantity" -> t.quantity?.let(::JsonPrimitive) ?: JsonNull
            "assignee" -> t.assignee?.let(::JsonPrimitive) ?: JsonNull
            else -> JsonNull
        }
    }
}
