package com.michaelp.doable.sync

import com.michaelp.doable.data.ServerJson
import com.michaelp.doable.data.ServerRows
import com.michaelp.doable.data.TaskEntity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** A task in a list's recycle bin (doable/deleted_tasks). */
data class DeletedTask(
    val task: TaskEntity,
    val stepsTotal: Int,
    /** When and by whom, if the server still has it (its change log keeps 90 days). */
    val deletedAt: String?,
    val deletedBy: String?,
) {
    /** What doable/deleted_tasks adds to each task row. */
    @Serializable
    private data class Extra(
        @SerialName("steps_total") val stepsTotal: Int = 0,
        @SerialName("deleted_at") val deletedAt: String? = null,
        @SerialName("deleted_by") val deletedBy: String? = null,
    )

    companion object {
        fun parse(result: JsonObject): List<DeletedTask> =
            result["tasks"]?.jsonArray?.map { e ->
                val o = e.jsonObject
                val extra = ServerJson.decodeFromJsonElement<Extra>(o)
                DeletedTask(ServerRows.task(o), extra.stepsTotal, extra.deletedAt, extra.deletedBy)
            } ?: emptyList()
    }
}
