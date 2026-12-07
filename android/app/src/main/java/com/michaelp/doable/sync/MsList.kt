package com.michaelp.doable.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One of my To Do lists (doable/ms/lists), or one Do-able list's sync status (doable/ms/list_status). */
data class MsList(
    val listId: String?,
    val remoteId: String?,
    val name: String,
    val icon: String?,
    val inbox: Boolean,
    val synced: Boolean,
) {
    companion object {
        fun parse(result: JsonObject): List<MsList> =
            result["lists"]?.jsonArray?.map { one(it.jsonObject) } ?: emptyList()

        fun one(o: JsonObject): MsList {
            fun s(key: String) = o[key]?.jsonPrimitive?.contentOrNull
            return MsList(
                listId = s("list_id"),
                remoteId = s("remote_id"),
                name = s("name") ?: "",
                icon = s("icon"),
                inbox = o["inbox"]?.jsonPrimitive?.booleanOrNull == true,
                synced = o["synced"]?.jsonPrimitive?.booleanOrNull == true,
            )
        }
    }
}
