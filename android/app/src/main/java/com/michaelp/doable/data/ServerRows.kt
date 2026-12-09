package com.michaelp.doable.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * How the server's JSON is read: unknown keys are ignored, a null where the app has a default
 * takes the default, and a missing required field (id, name, ...) throws.
 */
val ServerJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
}

/** Turns rows from doable/bootstrap and doable/changes into Room entities (Entities.kt holds the field names). */
object ServerRows {
    fun list(o: JsonObject): ListEntity = ServerJson.decodeFromJsonElement(o)
    fun member(o: JsonObject): MemberEntity = ServerJson.decodeFromJsonElement(o)
    fun task(o: JsonObject): TaskEntity = ServerJson.decodeFromJsonElement(o)
    fun step(o: JsonObject): StepEntity = ServerJson.decodeFromJsonElement(o)
    fun reminder(o: JsonObject): ReminderEntity = ServerJson.decodeFromJsonElement(o)
    fun myDay(o: JsonObject): MyDayEntity = ServerJson.decodeFromJsonElement(o)
    fun listPref(o: JsonObject): ListPrefEntity = ServerJson.decodeFromJsonElement(o)
    fun group(o: JsonObject): GroupEntity = ServerJson.decodeFromJsonElement(o)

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
                "kind" -> r.copy(kind = s?.content ?: ListKinds.TASKS)
                "dedup_done" -> r.copy(dedupDone = s?.booleanOrNull ?: false)
                else -> r
            }
        }
        return r
    }
}
