package com.michaelp.doable.data

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Turns rows from doable/bootstrap and doable/changes into Room entities. */
object ServerRows {
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.req(key: String): String = str(key) ?: error("missing $key")
    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0

    fun list(o: JsonObject) = ListEntity(
        id = o.req("id"), name = o.req("name"), icon = o.str("icon"), color = o.str("color"),
        ownerId = o.req("owner_id"), inboxOf = o.str("inbox_of"), exposeEntity = o.bool("expose_entity"),
        createdAt = o.req("created_at"), rev = o.long("rev"), deleted = o.bool("deleted"),
        kind = o.str("kind") ?: "tasks", dedupDone = o.bool("dedup_done"),
    )

    fun member(o: JsonObject) = MemberEntity(
        listId = o.req("list_id"), userId = o.req("user_id"), role = o.req("role"),
        rev = o.long("rev"), removed = o.bool("removed"),
    )

    fun task(o: JsonObject) = TaskEntity(
        id = o.req("id"), listId = o.req("list_id"), title = o.req("title"), notes = o.str("notes") ?: "",
        important = o.bool("important"), due = o.str("due"), recurrence = o.str("recurrence"),
        assignee = o.str("assignee"), position = o.str("position") ?: "", createdAt = o.req("created_at"),
        createdBy = o.str("created_by"), completedAt = o.str("completed_at"), completedBy = o.str("completed_by"),
        rev = o.long("rev"), deleted = o.bool("deleted"), quantity = o.str("quantity"),
    )

    fun step(o: JsonObject) = StepEntity(
        id = o.req("id"), taskId = o.req("task_id"), title = o.req("title"), done = o.bool("done"),
        position = o.str("position") ?: "", rev = o.long("rev"), deleted = o.bool("deleted"),
    )

    fun reminder(o: JsonObject) = ReminderEntity(
        taskId = o.req("task_id"), remindAt = o.req("remind_at"), rev = o.long("rev"), deleted = o.bool("deleted"),
    )

    fun myDay(o: JsonObject) = MyDayEntity(
        taskId = o.req("task_id"), date = o.req("date"), rev = o.long("rev"), deleted = o.bool("deleted"),
    )

    fun listPref(o: JsonObject) = ListPrefEntity(
        listId = o.req("list_id"), groupId = o.str("group_id"), position = o.str("position"), sort = o.str("sort"),
        showCompleted = (o["show_completed"] as? JsonPrimitive)?.booleanOrNull ?: true,
        rev = o.long("rev"), deleted = o.bool("deleted"),
    )

    fun group(o: JsonObject) = GroupEntity(
        id = o.req("id"), name = o.req("name"), position = o.str("position"),
        rev = o.long("rev"), deleted = o.bool("deleted"),
    )

    /** Applies a set of field values (as sent to the server) to a task. */
    fun applyToTask(t: TaskEntity, v: Map<String, JsonElement>): TaskEntity {
        var r = t
        for ((k, e) in v) {
            val s = (e as? JsonPrimitive)?.takeUnless { it is JsonNull }
            r = when (k) {
                "title" -> r.copy(title = s?.content ?: r.title)
                "notes" -> r.copy(notes = s?.content ?: "")
                "important" -> r.copy(important = s?.booleanOrNull ?: false)
                "due" -> r.copy(due = s?.content)
                "recurrence" -> r.copy(recurrence = s?.content)
                "position" -> r.copy(position = s?.content ?: "")
                "list_id" -> r.copy(listId = s?.content ?: r.listId)
                "completed_at" -> r.copy(completedAt = s?.content)
                "quantity" -> r.copy(quantity = s?.content)
                "assignee" -> r.copy(assignee = s?.content)
                else -> r
            }
        }
        return r
    }

    fun applyToStep(t: StepEntity, v: Map<String, JsonElement>): StepEntity {
        var r = t
        for ((k, e) in v) {
            val s = (e as? JsonPrimitive)?.takeUnless { it is JsonNull }
            r = when (k) {
                "title" -> r.copy(title = s?.content ?: r.title)
                "done" -> r.copy(done = s?.booleanOrNull ?: false)
                "position" -> r.copy(position = s?.content ?: "")
                else -> r
            }
        }
        return r
    }

    fun applyToPref(t: ListPrefEntity, v: Map<String, JsonElement>): ListPrefEntity {
        var r = t
        for ((k, e) in v) {
            val s = (e as? JsonPrimitive)?.takeUnless { it is JsonNull }
            r = when (k) {
                "group_id" -> r.copy(groupId = s?.content)
                "position" -> r.copy(position = s?.content)
                "sort" -> r.copy(sort = s?.content)
                "show_completed" -> r.copy(showCompleted = s?.booleanOrNull ?: true)
                else -> r
            }
        }
        return r
    }

    fun applyToGroup(t: GroupEntity, v: Map<String, JsonElement>): GroupEntity {
        var r = t
        for ((k, e) in v) {
            val s = (e as? JsonPrimitive)?.takeUnless { it is JsonNull }
            r = when (k) {
                "name" -> r.copy(name = s?.content ?: r.name)
                "position" -> r.copy(position = s?.content)
                else -> r
            }
        }
        return r
    }

    fun applyToList(t: ListEntity, v: Map<String, JsonElement>): ListEntity {
        var r = t
        for ((k, e) in v) {
            val s = (e as? JsonPrimitive)?.takeUnless { it is JsonNull }
            r = when (k) {
                "name" -> r.copy(name = s?.content ?: r.name)
                "icon" -> r.copy(icon = s?.content)
                "color" -> r.copy(color = s?.content)
                "kind" -> r.copy(kind = s?.content ?: "tasks")
                "dedup_done" -> r.copy(dedupDone = s?.booleanOrNull ?: false)
                else -> r
            }
        }
        return r
    }
}
