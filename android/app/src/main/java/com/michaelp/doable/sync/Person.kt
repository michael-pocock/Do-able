package com.michaelp.doable.sync

import com.michaelp.doable.data.ServerJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement

/** A Home Assistant person who can be added to lists. */
@Serializable
data class Person(val id: String, val name: String = "") {
    val initial: String get() = name.trim().take(1).uppercase().ifEmpty { "?" }

    companion object {
        /** The cached doable/users answer; entries that can't be read are left out. */
        fun parse(json: String?): List<Person> {
            if (json.isNullOrBlank()) return emptyList()
            val array = runCatching { ServerJson.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return emptyList()
            return array.mapNotNull { runCatching { ServerJson.decodeFromJsonElement<Person>(it) }.getOrNull() }
        }
    }
}
