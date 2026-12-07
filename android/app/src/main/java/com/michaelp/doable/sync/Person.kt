package com.michaelp.doable.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A Home Assistant person who can be added to lists. */
data class Person(val id: String, val name: String) {
    val initial: String get() = name.trim().take(1).uppercase().ifEmpty { "?" }

    companion object {
        fun parse(json: String?): List<Person> {
            if (json.isNullOrBlank()) return emptyList()
            val array = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return emptyList()
            return array.mapNotNull { e ->
                val o = e.jsonObject
                val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                Person(id, o["name"]?.jsonPrimitive?.content ?: "")
            }
        }
    }
}
