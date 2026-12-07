package com.michaelp.doable.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One of my lists as Microsoft To Do sync sees it (doable/ms/lists). */
data class MsList(
    val listId: String?,
    val remoteId: String?,
    val name: String,
    val icon: String?,
    val inbox: Boolean,
    val synced: Boolean,
) {
    /** Where the list is now: in both apps, or only one of them. */
    val where: String?
        get() = when {
            listId != null && remoteId != null -> null
            listId != null -> "Only in Do-able"
            else -> "Only in To Do"
        }

    companion object {
        fun parse(result: JsonObject): List<MsList> =
            result["lists"]?.jsonArray?.map { e ->
                val o = e.jsonObject
                fun s(key: String) = o[key]?.jsonPrimitive?.contentOrNull
                MsList(
                    listId = s("list_id"),
                    remoteId = s("remote_id"),
                    name = s("name") ?: "",
                    icon = s("icon"),
                    inbox = o["inbox"]?.jsonPrimitive?.booleanOrNull == true,
                    synced = o["synced"]?.jsonPrimitive?.booleanOrNull == true,
                )
            } ?: emptyList()
    }
}
