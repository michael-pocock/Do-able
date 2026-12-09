package com.michaelp.doable.sync

import com.michaelp.doable.data.ServerJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray

/** One of my To Do lists (doable/ms/lists), or one Do-able list's sync status (doable/ms/list_status). */
@Serializable
data class MsList(
    @SerialName("list_id") val listId: String? = null,
    @SerialName("remote_id") val remoteId: String? = null,
    val name: String = "",
    val icon: String? = null,
    val inbox: Boolean = false,
    val synced: Boolean = false,
) {
    companion object {
        fun parse(result: JsonObject): List<MsList> =
            result["lists"]?.jsonArray?.map { ServerJson.decodeFromJsonElement<MsList>(it) } ?: emptyList()

        fun one(o: JsonObject): MsList = ServerJson.decodeFromJsonElement(o)
    }
}
