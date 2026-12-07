package com.michaelp.doable.sync

import com.michaelp.doable.data.ServerRows
import com.michaelp.doable.data.TaskEntity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A task in a list's recycle bin (doable/deleted_tasks). */
data class DeletedTask(
    val task: TaskEntity,
    val stepsTotal: Int,
    /** When and by whom, if the server still has it (its change log keeps 90 days). */
    val deletedAt: String?,
    val deletedBy: String?,
) {
    companion object {
        fun parse(result: JsonObject): List<DeletedTask> =
            result["tasks"]?.jsonArray?.map { e ->
                val o = e.jsonObject
                DeletedTask(
                    task = ServerRows.task(o),
                    stepsTotal = o["steps_total"]?.jsonPrimitive?.intOrNull ?: 0,
                    deletedAt = o["deleted_at"]?.jsonPrimitive?.contentOrNull,
                    deletedBy = o["deleted_by"]?.jsonPrimitive?.contentOrNull,
                )
            } ?: emptyList()
    }
}
