package com.michaelp.doable.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Whether lists I make are shared at once, and with whom (HA user ids). Kept in my HA settings. */
data class DefaultSharing(val enabled: Boolean, val userIds: Set<String>) {
    fun toValues(): Map<String, JsonElement> = mapOf(
        KEY_ENABLED to JsonPrimitive(enabled),
        KEY_USERS to JsonArray(userIds.sorted().map(::JsonPrimitive)),
    )

    companion object {
        const val KEY_ENABLED = "default_share"
        const val KEY_USERS = "default_share_users"

        fun parse(settings: JsonObject?): DefaultSharing {
            val enabled = runCatching { settings?.get(KEY_ENABLED)?.jsonPrimitive?.booleanOrNull }.getOrNull() ?: false
            val users = (settings?.get(KEY_USERS) as? JsonArray)
                ?.mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                ?.toSet() ?: emptySet()
            return DefaultSharing(enabled, users)
        }
    }
}
